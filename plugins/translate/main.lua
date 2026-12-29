-- 翻译插件（翻译栏，Lua 脚本插件，SSE 流式）
--
-- 样子照三星键盘的翻译：键盘上方一行输入栏，左边圆钮是目标语言，右边关闭。
-- 在栏里打字，停一下宿主就调 generate，这里流式请求用户自己的 OpenAI 兼容接口，
-- 宿主边收边把译文写进应用输入框（manifest capabilities.tool.display: live）。
--
-- 离线翻译（宿主 host.translate，manifest capabilities.offline_translate）：
--   填了 API 密钥 → 在线（同以前）；连不上接口（没网）且离线模型已下载 → 这一句改用离线。
--   没填 API 密钥 → 离线：中英、中日、英日互译，模型在「扩展 › 模型」或栏里「下载」。
--
-- 原文语言是「自动检测」（默认）时是互译：「母语」= 界面语言（host.uiLanguage，旧宿主没有就是简体中文）。
--   打的是母语 → 译成「翻译成」选的语言；打的是别的语言 → 译成母语。中文界面默认就是中英互译。
--   旧宿主没有 host.translate：和以前一样，只能用接口。
--
-- 工具面板契约（display: live）：
--   onPanelInput(text)       栏里的字
--   onPanelAction(actionId)  generate：翻译栏里的字（取消上一次没完的请求）；lang：换目标语言；
--                            select:<key>:<语言>：选源语言/目标语言；swap：源语言和目标语言对调
--   getPanelState(_)         items[1] = 译文（生成中是已收到的一段），loading = 还在收；
--                            ui 第一个按钮 = 栏左边的圆钮，第一段文字 = 输入栏提示。
--                            新宿主（1.15.87 起）认两个 select（源语言、目标语言）：栏左边画成「源 ⇄ 目标」，
--                            style = "fallback" 的圆钮就不画；style = "quick" 的 select 是长按工具栏「翻译」弹出的列表；
--                            style = "swap" 的按钮是中间的箭头。旧宿主只看第一个按钮，照旧是圆钮。

local plugin = {}

-- 接口（服务商、密钥、地址、模型、请求头、出错提示）和在线翻译的请求，跟「AI 改写」「AI 回复」共用宿主内置的一份
-- （1.16.12 起，require("cyime_ai")）；接口密钥也只存一份，在哪个插件的设置里填都一样。
local ai = require("cyime_ai")

local KEY_TARGET_LANG = "targetLang"
local KEY_SOURCE_LANG = "sourceLang"
local AUTO = "自动检测"

local MAX_CHARS = 1000
local TIMEOUT_MS = ai.TIMEOUT_MS

-- 圆钮上依次换的目标语言（name 写进提示词，chip 画在圆钮上）
-- code：宿主离线翻译的语言代码
-- short：翻译栏「源 ⇄ 目标」和它的列表里只画一个字（存的设置值还是 name）；以后加繁体用「繁」，别跟「中」撞
local LANGS = {
  { name = "英文", chip = "EN", short = "英", code = "en" },
  { name = "日文", chip = "日", short = "日", code = "ja" },
  { name = "韩文", chip = "韩", short = "韩", code = "ko" },
  { name = "简体中文", chip = "中", short = "中", code = "zh" },
}
local AUTO_SHORT = "自"

-- ================= 工具 =================

local UTF8_CHAR = ai.UTF8_CHAR
local trim = ai.trim
local SPARK = ai.SPARK
local usesSpark = ai.usesSpark
local ITS = "https://itrans.xf-yun.com/v1/its"
local function usesIts() return host.config.get("provider") == ITS end
-- 讯飞机器翻译（只有翻译有）的密钥不跟另两个插件共用
local function providerKey()
  if usesIts() then return trim(host.config.get("itsKey")) end
  return ai.providerKey()
end

local function charCount(s)
  local n = 0
  for _ in tostring(s or ""):gmatch(UTF8_CHAR) do n = n + 1 end
  return n
end


local function langIndex()
  local name = trim(host.config.get(KEY_TARGET_LANG) or "")
  for i, l in ipairs(LANGS) do
    if l.name == name then return i end
  end
  return 1
end

local function targetLang() return LANGS[langIndex()] end

-- 源语言：nil = 自动检测（默认）
local function sourceLang()
  local name = trim(host.config.get(KEY_SOURCE_LANG) or "")
  for _, l in ipairs(LANGS) do
    if l.name == name then return l end
  end
  return nil
end

local function langByName(name)
  for _, l in ipairs(LANGS) do
    if l.name == name then return l end
  end
  return nil
end

local function langNames()
  local names = {}
  for i, l in ipairs(LANGS) do names[i] = l.name end
  return names
end

local function sourceNames()
  local names = { AUTO }
  for _, l in ipairs(LANGS) do names[#names + 1] = l.name end
  return names
end

-- 选目标语言：和源语言一样时两边对调（不会出现「英文 → 英文」）
local function setTarget(name)
  local lang = langByName(name)
  if lang == nil then return end
  local src = sourceLang()
  if src ~= nil and src.name == lang.name then host.config.set(KEY_SOURCE_LANG, targetLang().name) end
  host.config.set(KEY_TARGET_LANG, lang.name)
end

local function setSource(name)
  if name == AUTO then
    host.config.set(KEY_SOURCE_LANG, AUTO)
    return
  end
  local lang = langByName(name)
  if lang == nil then return end
  if lang.name == targetLang().name then
    -- 源语言选成了目标语言：目标换成原来的源语言，原来是自动检测就换成中英里的另一个
    local src = sourceLang()
    host.config.set(KEY_TARGET_LANG, src ~= nil and src.name or (lang.code == "zh" and "英文" or "简体中文"))
  end
  host.config.set(KEY_SOURCE_LANG, lang.name)
end

-- 对调：自动检测时，源语言变成原来的目标语言，目标换成中英里的另一个
local function swapLangs()
  local src, to = sourceLang(), targetLang()
  host.config.set(KEY_SOURCE_LANG, to.name)
  if src ~= nil then
    host.config.set(KEY_TARGET_LANG, src.name)
  else
    host.config.set(KEY_TARGET_LANG, to.code == "zh" and "英文" or "简体中文")
  end
end


-- ================= 互译 =================

-- 母语：界面语言对应的那一种；认不出、旧宿主没有 host.uiLanguage 时是简体中文
local function nativeLang()
  local tag = ""
  if type(host.uiLanguage) == "function" then
    local ok, v = pcall(host.uiLanguage)
    if ok and v ~= nil then tag = tostring(v) end
  end
  local code = tag:match("^(%a+)") or ""
  for _, l in ipairs(LANGS) do
    if l.code == code then return l end
  end
  return langByName("简体中文")
end

-- 互译的另一边：「翻译成」选的语言；它就是母语时，换成中英里的另一个
local function otherLang()
  local to, native = targetLang(), nativeLang()
  if to.code ~= native.code then return to end
  return langByName(native.code == "zh" and "英文" or "简体中文")
end

-- 原文是哪种语言：和 AI 改写的「翻译」同一个判法（ai.detectLang：谚文 = 韩文，假名 = 日文，汉字和字母看哪个多）
local detectCode = ai.detectLang

-- 这一句从哪种语言译成哪种：from 为 nil 表示不说原文语言（提示词写「这段话」）
local function directionFor(text)
  local src = sourceLang()
  if src ~= nil then return src, targetLang() end
  local native = nativeLang()
  if detectCode(text) == native.code then return nil, otherLang() end
  return nil, native
end

-- ================= 离线翻译 =================

local function hasOffline() return host.translate ~= nil end

-- 汉字、假名、谚文：有这些就当中文原文
local function hasCjk(text)
  for ch in tostring(text or ""):gmatch(UTF8_CHAR) do
    local b1, b2 = ch:byte(1, 2)
    if #ch == 3 and b1 >= 0xE3 and b1 <= 0xED then
      -- U+3040–U+DFFF：假名、CJK 统一汉字、谚文（U+3000–U+303F 的中文标点不算）
      if b1 > 0xE3 or b2 >= 0x81 then return true end
    elseif #ch == 4 and b1 == 0xF0 and b2 >= 0xA0 then
      return true  -- CJK 扩展 B 以后
    end
  end
  return false
end

local OFFLINE_LANGS = { zh = true, en = true, ja = true }
local function canTranslatePair(a, b) return a ~= b and OFFLINE_LANGS[a] and OFFLINE_LANGS[b] end

-- 自动检测（互译）时离线要两个方向：母语 → 另一边是第一个
local function offlineDirection()
  local src = sourceLang()
  if src ~= nil then
    local to = targetLang().code
    if canTranslatePair(src.code, to) then return src.code, to end
    return nil, nil
  end
  local native, other = nativeLang().code, otherLang().code
  if canTranslatePair(native, other) then return native, other end
  return nil, nil
end

-- 这一句的离线方向
local function offlineDirectionFor(text)
  local src = sourceLang()
  if src ~= nil then return offlineDirection() end
  local native, other = nativeLang().code, otherLang().code
  local detected = detectCode(text)
  if detected == native and canTranslatePair(native, other) then return native, other end
  if canTranslatePair(detected, native) then return detected, native end
  return nil, nil
end

-- 自动检测时，用户可能在默认中英栏里粘贴日文。下载按钮必须跟随实际请求。
local function panelDirection(text)
  local from, to = offlineDirection()
  if sourceLang() ~= nil then return from, to, false end
  if trim(text) ~= "" then
    local actual, target = offlineDirectionFor(text)
    if actual ~= from and actual ~= to then return actual, target, false end
  end
  return from, to, true
end

local function offlineStatus(from, to, both)
  local state, progress, size = host.translate.status(from, to)
  if both and state ~= "unsupported" then
    local s2, p2, z2 = host.translate.status(to, from)
    if state == "missing" and s2 == "missing" then
      return state, progress, size + z2, from, to
    end
    if state == "ready" or s2 == "missing" or s2 == "unsupported" then return s2, p2, z2, to, from end
  end
  return state, progress, size, from, to
end

-- 离线不支持当前语言时的说明
local function offlineUnsupportedText()
  local src = sourceLang()
  if src ~= nil then
    return src.name .. "翻成" .. targetLang().name .. "没有离线模型，请换语言或在设置里填 API"
  end
  return "离线支持中英、中日和英日互译，请换语言或在设置里填 API"
end
-- 去掉模型常加的外壳：代码块、整段引号、「译文：」开头
local QUOTES = {
  { "\"", "\"" }, { "“", "”" }, { "「", "」" }, { "『", "』" }, { "'", "'" },
}

local function cleanOutput(out)
  local s = trim(out)
  s = s:gsub("^```[%w%-]*%s*", ""):gsub("%s*```$", "")
  s = trim(s)
  for _, prefix in ipairs({ "译文：", "译文:", "翻译：", "翻译:", "Translation:", "translation:" }) do
    if s:sub(1, #prefix) == prefix then s = trim(s:sub(#prefix + 1)) end
  end
  for _, q in ipairs(QUOTES) do
    local a, b = q[1], q[2]
    if #s > #a + #b and s:sub(1, #a) == a and s:sub(-#b) == b then
      local inner = s:sub(#a + 1, -#b - 1)
      -- 里面还有同样的引号就不是整段包着的，不剥
      if not inner:find(a, 1, true) and not inner:find(b, 1, true) then s = trim(inner) end
    end
  end
  return s
end

local serverMessage = ai.serverMessage
local httpErrorText = ai.httpErrorText

-- ================= 状态 =================

local source = ""        -- 栏里的字
local buffer = ""        -- 收到的译文
local generating = false
local notice = ""        -- 出错的原因（显示成输入栏提示）
local sessionId = -1
local token = nil        -- 当前请求；旧请求的回调对不上就丢掉
local offlineId = -1     -- 当前离线翻译请求
local offlineUsed = false -- 这一句是离线翻的（提示里标「离线」）

local function fail(message)
  notice = message
  generating = false
  host.logError(message)
end

local function closeCurrent()
  token = nil
  if sessionId >= 0 and host.http ~= nil and host.http.closeStream ~= nil then
    pcall(host.http.closeStream, sessionId)
  end
  sessionId = -1
  if offlineId >= 0 and hasOffline() then pcall(host.translate.cancel, offlineId) end
  offlineId = -1
  generating = false
end

-- 离线翻一句。原文已经是目标语言（译成英文却打的英文）就原样给出
local function translateOffline(text)
  offlineUsed = true
  local from, to = offlineDirectionFor(text)
  if from == nil then
    fail(offlineUnsupportedText())
    return
  end
  local state, progress, size = host.translate.status(from, to)
  if state == "unsupported" then
    fail("这台手机不支持离线翻译，要在设置里填 API")
    return
  elseif state == "missing" then
    local first, second, both = panelDirection(text)
    if both then
      local _, _, pairSize = offlineStatus(first, second, both)
      size = pairSize
    end
    fail("离线翻译要先下载模型（约 " .. tostring(size) .. " MB）：点左边「下载」")
    return
  elseif state == "downloading" then
    fail("离线模型下载中 " .. tostring(progress) .. "%，下完就能翻")
    return
  end
  local mine = {}
  token = mine
  generating = true
  local id = host.translate.run(text, from, to, {
    onDone = function(out)
      if token ~= mine then return end
      buffer = out or ""
      generating = false
      offlineId = -1
      if trim(buffer) == "" then fail("离线翻译没有结果") end
    end,
    onError = function(message)
      if token ~= mine then return end
      offlineId = -1
      fail(tostring(message or "离线翻译出错"))
    end,
  })
  -- 结果可能在 run 返回前就回来了（已交付就不再记 id）
  if token == mine and generating and id ~= nil and id >= 0 then offlineId = id end
end

-- 接口连不上（没网，不是接口报错）时这一句能不能改用离线
local function canFallBackOffline(text)
  if not hasOffline() then return false end
  local from, to = offlineDirectionFor(text)
  if from == nil then return false end
  return host.translate.status(from, to) == "ready"
end

-- 这一句的请求消息（和 AI 改写的「翻译」同一套提示词，见 ai.translateMessages）
local function messagesFor(text)
  local from, to = directionFor(text)
  return ai.translateMessages(text, to.name, from and from.name)
end

local function requestParts(text, stream)
  return ai.chatParts(messagesFor(text), ai.TRANSLATE_TEMPERATURE, stream)
end

local contentOf = ai.contentOf

-- 同步请求：宿主没有流式接口时用，也给「测试接口」用。返回 content, err
local function base64Decode(encoded)
  local alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
  local bytes, bits, value = {}, 0, 0
  for c in encoded:gmatch(".") do
    if c == "=" then break end
    local digit = alphabet:find(c, 1, true)
    if not digit then return nil end
    value, bits = value * 64 + digit - 1, bits + 6
    if bits >= 8 then
      bits = bits - 8
      bytes[#bytes + 1] = string.char(math.floor(value / 2^bits))
      value = value % 2^bits
    end
  end
  return table.concat(bytes)
end

local function itsSource(text)
  local source = sourceLang()
  if source then return source.code end
  -- The API requires a source language. Kana and Hangul distinguish mixed Japanese/Korean from Chinese.
  for c in text:gmatch(UTF8_CHAR) do
    if (c >= "ぁ" and c <= "ヿ") or (c >= "ｦ" and c <= "ﾟ") then return "ja" end
    if (c >= "가" and c <= "힣") or (c >= "ㄱ" and c <= "ㆎ") then return "ko" end
  end
  return hasCjk(text) and "zh" or "en"
end

local function itsRequest(text, from, to)
  local id, key, secret = trim(host.config.get("itsAppId")), providerKey(), trim(host.config.get("itsSecret"))
  if id == "" or key == "" or secret == "" then return nil, "请填写机器翻译的 APPID、APIKey 和 APISecret" end
  if from == to then return text end
  if not host.crypto then return nil, "请升级输入法以使用讯飞机器翻译" end
  local domain = "itrans.xf-yun.com"
  local date = host.crypto.utcTime("EEE, dd MMM yyyy HH:mm:ss 'GMT'")
  local signature = host.crypto.base64(host.crypto.hmacSha256(secret,
    "host: " .. domain .. "\ndate: " .. date .. "\nPOST /v1/its HTTP/1.1"))
  local authorization = host.crypto.base64('api_key="' .. key .. '", algorithm="hmac-sha256", headers="host date request-line", signature="' .. signature .. '"')
  local function escape(value)
    return (value:gsub("[^%w%-._~]", function(c) return string.format("%%%02X", c:byte()) end))
  end
  local url = "https://" .. domain .. "/v1/its?host=" .. domain .. "&date=" .. escape(date) .. "&authorization=" .. escape(authorization)
  local body = { header = { app_id = id, status = 3 },
    parameter = { its = { from = from == "zh" and "cn" or from, to = to == "zh" and "cn" or to, result = {} } },
    payload = { input_data = { encoding = "utf8", status = 3, text = host.crypto.base64(text) } } }
  local resp = host.http.request("POST", url, { ["Content-Type"] = "application/json" }, host.json.encode(body), TIMEOUT_MS)
  if not resp then return nil, "连不上接口：讯飞机器翻译" end
  if resp.status ~= 200 then return nil, httpErrorText(resp.status, "") end
  local data = host.json.decode(resp.text or "")
  if not data or not data.header then return nil, "讯飞机器翻译返回的数据格式有误" end
  if tonumber(data.header.code) ~= 0 then return nil, "讯飞机器翻译错误 " .. tostring(data.header.code) end
  local encoded = data.payload and data.payload.result and data.payload.result.text
  local decoded = type(encoded) == "string" and base64Decode(encoded)
  local result = decoded and host.json.decode(decoded)
  local dst = result and result.trans_result and result.trans_result.dst
  if type(dst) ~= "string" or dst == "" then return nil, "讯飞机器翻译未返回译文" end
  return dst
end

local function requestOnce(text)
  if usesIts() then
    local from, to = directionFor(text)
    return itsRequest(text, from and from.code or itsSource(text), to.code)
  end
  return ai.chat(messagesFor(text), ai.TRANSLATE_TEMPERATURE)
end

local function translate(text)
  closeCurrent()
  buffer = ""
  notice = ""
  offlineUsed = false
  if trim(text) == "" then return end
  if charCount(text) > MAX_CHARS then
    fail("字太多了（超过 " .. MAX_CHARS .. " 字），分几句翻")
    return
  end
  if usesSpark() and providerKey() == "" then
    fail("请填写讯飞星火 X2 的 APIPassword")
    return
  end
  if not usesIts() and providerKey() == "" then
    if hasOffline() then
      translateOffline(text)
    else
      fail("还没填 API 密钥：点左边「设置」")
    end
    return
  end
  if usesIts() or host.http.stream == nil then
    generating = true
    local content, err = requestOnce(text)
    generating = false
    if err ~= nil and err:sub(1, #"连不上接口") == "连不上接口" and canFallBackOffline(text) then
      translateOffline(text)
    elseif err ~= nil then fail(err) else buffer = content end
    return
  end
  local mine = {}
  token = mine
  generating = true
  local url, headers, body = requestParts(text, true)
  local id = host.http.stream(url, headers, {
    onData = function(chunk)
      if token ~= mine or chunk == nil or chunk == "" or chunk == "[DONE]" then return end
      local data = host.json.decode(chunk)
      if type(data) == "table" and type(data.choices) == "table" and data.choices[1] ~= nil then
        local delta = data.choices[1].delta
        if type(delta) == "table" and type(delta.content) == "string" then
          buffer = buffer .. delta.content
        end
      end
    end,
    onDone = function(fullText)
      if token ~= mine then return end
      -- 有的接口不管 stream=true，整段一次回来
      if buffer == "" and fullText ~= nil and fullText ~= "" then
        buffer = contentOf(fullText) or ""
      end
      generating = false
      sessionId = -1
      if trim(buffer) == "" then fail("接口没有返回译文") end
    end,
    onError = function(message)
      if token ~= mine then return end
      sessionId = -1
      -- 宿主把 HTTP 错误写成「HTTP 400: 回包前 300 字」
      local status, rest = tostring(message or ""):match("^HTTP (%d+):?%s*(.*)$")
      status = tonumber(status)
      if status ~= nil then
        if ai.rejectsTemperature(status, rest) and ai.markNoTemperature() then
          translate(text)  -- 不带 temperature 再翻一次
          return
        end
        fail(httpErrorText(status, serverMessage(rest, providerKey())))
        return
      end
      -- 不是接口报错，是网络断了：离线模型在就这一句改用离线
      if canFallBackOffline(text) then
        translateOffline(text)
        return
      end
      fail("翻译出错：" .. tostring(message or "未知错误"))
    end,
  }, TIMEOUT_MS, "POST", body)
  if token ~= mine then return end
  if id == nil or id < 0 then
    -- 没排上请求（多半没网）：离线模型在就改用离线；联网没授权等原因照旧提示
    local reason = host.http.lastError() or "未知错误"
    token = nil
    if canFallBackOffline(text) and not tostring(reason):find("授权", 1, true) then
      translateOffline(text)
      return
    end
    fail("连不上接口：" .. reason)
    return
  end
  sessionId = id
end

-- ================= 设置 =================

function plugin.getSettingsSchema()
  ai.fillConnectionDefaults()
  local names = langNames()
  local fields = {
    ai.providerField({ { value = ITS, label = "讯飞机器翻译", help = "机器翻译对应 itrans.xf-yun.com。" } }, "接口"),
    { key = "testConnection", label = "测试接口", type = "button", section = "接口" },
    { key = KEY_SOURCE_LANG, label = "原文语言", type = "select", options = sourceNames(),
      defaultValue = AUTO, section = "翻译", helpText = AUTO .. "：打" .. nativeLang().name .. "译成「翻译成」的语言，打别的语言译成"
        .. nativeLang().name .. "（跟界面语言）。翻译栏左边点「" .. AUTO .. "」也能换" },
    { key = KEY_TARGET_LANG, label = "翻译成", type = "select", options = names,
      defaultValue = LANGS[1].name, section = "翻译", helpText = "翻译栏左边、长按工具栏的「翻译」也能换" },
  }
  if hasOffline() then
    fields[#fields + 1] = { key = "downloadOffline", label = "下载离线模型", type = "button", section = "离线翻译",
      helpText = "下载所选语言需要的模型。中日互译在本机经英语中转，已下载的中英模型会复用。没填 API 密钥或连不上接口时使用" }
  end
  -- 旧宿主显示全部服务的独立字段；新版按所选服务显示并校验。
  local providerFields = ai.connectionFields({ section = "接口", apiKeyOptional = hasOffline(),
    apiKeyHelp = hasOffline() and "不填就用离线翻译（中英、中日、英日互译）" or nil })
  -- 讯飞机器翻译只有翻译用，密钥只存在这个插件里
  for _, f in ipairs({
    { key = "itsAppId", label = "APPID", type = "text", requiredWhenVisible = true, section = "接口" },
    { key = "itsKey", label = "APIKey", type = "secret", requiredWhenVisible = true, section = "接口" },
    { key = "itsSecret", label = "APISecret", type = "secret", requiredWhenVisible = true, section = "接口" },
  }) do
    f.visibleWhen = { key = "provider", value = ITS }
    providerFields[#providerFields + 1] = f
  end
  local index = 2
  for _, field in ipairs(providerFields) do
    table.insert(fields, index, field)
    index = index + 1
  end
  return fields
end

-- 设置页与翻译栏下载同一组模型，自动检测时补齐双向。
function plugin.downloadOffline()
  if not hasOffline() then return "这个版本没有离线翻译" end
  local from, to = offlineDirection()
  if from == nil then return offlineUnsupportedText() end
  local short = { zh = "中", en = "英", ja = "日" }
  local pairs_ = { { from, to } }
  if sourceLang() == nil then pairs_[2] = { to, from } end
  local started, total = {}, 0
  for _, pair in ipairs(pairs_) do
    local name = short[pair[1]] .. "译" .. short[pair[2]]
    local state, _, size = host.translate.status(pair[1], pair[2])
    if state == "unsupported" then return "这台手机不支持离线翻译" end
    if state == "missing" then
      local err = host.translate.download(pair[1], pair[2])
      if err ~= nil then return err end
      started[#started + 1] = name
      total = total + (tonumber(size) or 0)
    elseif state == "downloading" then
      started[#started + 1] = name
    end
  end
  if #started == 0 then return nil end  -- 都已下载：显示「成功」
  return "正在下载" .. table.concat(started, "、") .. (total > 0 and ("（约 " .. total .. " MB）") or "") .. "，进度在「扩展 › 模型」"
end

-- 设置页「测试接口」按钮：nil = 成功，字符串 = 失败原因
function plugin.testConnection()
  if usesIts() then
    local _, err = itsRequest("你好，明天见。", "zh", "en")
    return err
  end
  if providerKey() == "" then return "还没填 API 密钥" end
  local content, err = requestOnce("你好，明天见。")
  if err ~= nil then return err end
  if trim(content) == "" then return "接口能用，但没有返回译文" end
  return nil
end

-- ================= 面板 =================

-- 栏上和列表里显示的单字（optionLabels，宿主认得就画它，不认得照旧画全名）
local function shortLabels()
  local labels = { [AUTO] = AUTO_SHORT }
  for _, l in ipairs(LANGS) do labels[l.name] = l.short end
  return labels
end

-- 新宿主画成「源 ⇄ 目标」的两个选择和中间的箭头；旧宿主不认，只看第一个按钮
local function langNodes()
  local src = sourceLang()
  local labels = shortLabels()
  return {
    { type = "select", key = KEY_SOURCE_LANG, label = "原文", value = src and src.name or AUTO, options = sourceNames(),
      optionLabels = labels },
    { type = "button", key = "swap", label = "⇄", style = "swap" },
    { type = "select", key = KEY_TARGET_LANG, label = "翻译成", value = targetLang().name, options = langNames(),
      optionLabels = labels, style = "quick" },
  }
end

-- 栏的节点：圆钮 + 提示，圆钮是换语言的就标成 fallback（新宿主画「源 ⇄ 目标」代替它）
local function withLangs(chip, hint)
  local nodes = { chip, { type = "text", value = hint } }
  if chip.key == "lang" then chip.style = "fallback" end
  for _, n in ipairs(langNodes()) do nodes[#nodes + 1] = n end
  return nodes
end

-- 栏里平时的提示：互译时两种语言都写上
local function readyHint()
  -- 用单字简称（「中英互译」），栏上不再出「简体中文」全名（11-22 他：显示 中 英 日 就够了）
  if sourceLang() == nil then return "打字，停一下" .. nativeLang().short .. otherLang().short .. "互译" end
  return "打字，停一下译成" .. targetLang().name
end

-- 没填 API 密钥时的栏：离线模型在就照常打字；没下载时圆钮是「下载」
local function offlineUi()
  local lang = targetLang()
  local from, to, both = panelDirection(source)
  if from == nil then
    return withLangs({ type = "button", key = "lang", label = lang.chip },
      notice ~= "" and notice or offlineUnsupportedText())
  end
  local state, progress, size = offlineStatus(from, to, both)
  if state == "unsupported" then
    return withLangs({ type = "button", key = "host:settings", label = "设置" },
      "当前版本或设备不支持这个离线方向，请换语言或填接口")
  elseif state == "missing" then
    return withLangs({ type = "button", key = "download", label = "下载" },
      notice ~= "" and notice or ("离线翻译要先下载模型（约 " .. tostring(size) .. " MB）：点左边「下载」"))
  elseif state == "downloading" then
    return withLangs({ type = "button", key = "lang", label = lang.chip },
      "离线模型下载中 " .. tostring(progress) .. "%，下完就能翻")
  end
  return withLangs({ type = "button", key = "lang", label = lang.chip },
    notice ~= "" and notice or (readyHint() .. "（离线）"))
end

local function buildUi()
  if usesSpark() and providerKey() == "" then
    return withLangs({ type = "button", key = "host:settings", label = "设置" }, "请填写讯飞星火 X2 的 APIPassword")
  end
  if usesIts() and (providerKey() == "" or trim(host.config.get("itsAppId")) == "" or trim(host.config.get("itsSecret")) == "") then
    return withLangs({ type = "button", key = "host:settings", label = "设置" }, "请填写讯飞机器翻译的 APPID、APIKey 和 APISecret")
  end
  if providerKey() == "" then
    if hasOffline() then return offlineUi() end
    return {
      { type = "button", key = "host:settings", label = "设置" },
      { type = "text", value = "先填接口：点左边「设置」" },
    }
  end
  local lang = targetLang()
  local hint = notice ~= "" and notice or (readyHint() .. (offlineUsed and "（离线）" or ""))
  return withLangs({ type = "button", key = "lang", label = lang.chip }, hint)
end

function plugin.getPanelState(_)
  local items = {}
  -- 离线译文不用剥外壳（那是给大模型的回答用的），原文带的引号要留着
  local out = (generating or offlineUsed or usesIts()) and trim(buffer) or cleanOutput(buffer)
  if out ~= "" then items[1] = { id = "result", text = out } end
  return { items = items, loading = generating, ui = buildUi() }
end

function plugin.onPanelInput(text)
  source = text or ""
end

function plugin.onPanelAction(actionId)
  if actionId == "generate" then
    translate(source)
  elseif actionId == "lang" or actionId == "swap" or actionId:sub(1, 7) == "select:" then
    if actionId == "lang" then
      setTarget(LANGS[langIndex() % #LANGS + 1].name)
    elseif actionId == "swap" then
      swapLangs()
    else
      local key, name = actionId:match("^select:([^:]+):(.+)$")
      if key == KEY_TARGET_LANG then setTarget(name)
      elseif key == KEY_SOURCE_LANG then setSource(name) end
    end
    -- 宿主接着会按新语言重新 generate
    closeCurrent()
    buffer = ""
    notice = ""
  elseif actionId == "download" and hasOffline() then
    -- 栏里的「下载」：只下当前方向（宿主接着重新 generate，提示变成下载进度）
    local from, to, both = panelDirection(source)
    closeCurrent()
    buffer = ""
    notice = ""
    if from ~= nil then
      -- 互译要两个方向，没下的都下
      local pairs_ = { { from, to } }
      if both then pairs_[2] = { to, from } end
      for _, p in ipairs(pairs_) do
        if host.translate.status(p[1], p[2]) == "missing" then
          local err = host.translate.download(p[1], p[2])
          if err ~= nil then notice = err; break end
        end
      end
    end
  end
end

function plugin.onPanelItemClick(_) end

function plugin.onUnload()
  closeCurrent()
end

-- 测试用（宿主不调用）
plugin._cleanOutput = cleanOutput
plugin._hasCjk = hasCjk
plugin._detectCode = detectCode

return plugin
