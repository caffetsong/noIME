-- AI 回复插件（Lua 脚本插件，同步全链路）
--
-- 用法：先复制对方的消息，再点键盘菜单里的「AI 回复」，点一条回复发到输入框。
--
-- 职责划分：
--   Lua   = prompt 模板组装 + 调用 LLM（host.http.request）+ 解析候选列表
--   宿主  = 全屏纯展示面板（InfoPanel：ui 节点树 + items 候选点选上屏）+ 通用原语：
--     host.http.request  同步 HTTP（第 5 参 timeoutMillis 覆盖长生成超时）
--     host.json          JSON 编解码
--     host.config        配置存储
--
-- 工具面板契约（host 调用，display: passive）：
--   getPanelState(inputText)  返回面板状态 { items, ui, loading }（入参为宿主收集的上下文）
--   onPanelInput(text)        输入变化（passive 无输入框，保留兼容）
--   onPanelAction(actionId)   ui 节点 action 点击（generate = 调用 LLM）
--   onPanelItemClick(itemId)  点候选（上屏由宿主完成）

local plugin = {}

-- 接口（服务商、密钥、地址、模型、请求头、出错提示）和翻译、AI 改写共用宿主内置的一份（1.16.12 起）
local ai = require("cyime_ai")

local KEY_PROMPT = "prompt"

local DEFAULTS = {
  prompt = "你是我的智能回复助手。请根据对方消息生成 3~5 条简洁、自然、符合我语气的中文回复候选，每条不超过 30 字。严格按以下格式输出：只输出一个 JSON 对象，格式为 {\"candidates\": [\"好的呀\", \"马上来\", \"稍等片刻\"]}，candidates 是候选文本数组，不要编号、不要解释、不要任何其他文字。对方消息：{context}",
}

local lastContext = ""
local lastError = ""
local cachedItems = {}
local generating = false

-- ================= 工具函数 =================

local trim = ai.trim
local providerKey = ai.providerKey

-- 把 LLM 输出的多行文本拆成候选列表（去除编号/引号前缀，JSON 解析失败的兜底）
local function splitCandidates(text)
  local lines = {}
  for line in text:gmatch("[^\n]+") do
    local t = trim(line)
    t = t:gsub("^%s*[-%d%.%)%]%s]*", ""):gsub("^[\"']", ""):gsub("[\"']$", "")
    t = trim(t)
    if t ~= "" then lines[#lines + 1] = t end
  end
  return lines
end

-- 从模型输出中提取 JSON（剥离 ```json 代码块包裹，取首个 { 或 [ 到末尾对应括号的区间）
local function extractJson(text)
  local t = text:gsub("```[%w]*", ""):gsub("```", "")
  t = trim(t)
  local startIdx = t:find("[{%[]")
  if startIdx == nil then return nil end
  local endIdx = t:reverse():find("[}%]]")
  if endIdx == nil then return nil end
  local lastIdx = #t - endIdx + 1
  if lastIdx <= startIdx then return nil end
  return t:sub(startIdx, lastIdx)
end

-- 解析候选：优先 JSON 对象（prompt 已要求 {"candidates": [...]}），兼容直接数组，失败时按行拆分兜底
local function parseCandidates(content)
  local items = {}
  local json = extractJson(content or "")
  if json ~= nil then
    local data = host.json.decode(json)
    local list = data
    if type(data) == "table" and data.candidates ~= nil then
      list = data.candidates
    end
    if type(list) == "table" then
      for _, v in ipairs(list) do
        if type(v) == "string" then
          local t = trim(v)
          if t ~= "" then items[#items + 1] = { id = tostring(#items + 1), text = t } end
        end
      end
    end
    if #items > 0 then return items end
  end
  for _, line in ipairs(splitCandidates(content or "")) do
    items[#items + 1] = { id = tostring(#items + 1), text = line }
  end
  return items
end

-- ================= 配置 schema（与 manifest 一致，插件中心表单数据源） =================

function plugin.getSettingsSchema()
  ai.fillConnectionDefaults()
  local fields = {
    { type = "section", label = "接口" },
    ai.providerField(),
    { key = "testConnection", label = "测试接口", type = "button" },
    { type = "section", label = "提示词（清空就恢复默认）" },
    {
      key = KEY_PROMPT,
      label = "提示词",
      type = "textarea",
      defaultValue = DEFAULTS.prompt,
      helpText = "{context} 换成对方的消息",
    },
  }
  -- 旧宿主显示全部服务的独立字段；新版按所选服务显示并校验。
  local index = 3
  for _, field in ipairs(ai.connectionFields()) do
    table.insert(fields, index, field)
    index = index + 1
  end
  return fields
end

-- ================= 工具面板契约 =================

-- ui 节点树（统一 UiNode 白名单 type：section/text/metric/divider/button）：
--   未生成 → 对方消息预览 + "生成回复"按钮；失败 → 错误提示 + 重试按钮；
--   生成中 → 空 ui（loading 字段驱动宿主显示加载态）；有候选 → 提示文字（items 由宿主渲染）
local function buildUi()
  local ui = {}
  -- 没填密钥：一打开就说，先去设置
  if providerKey() == "" then
    ui[#ui + 1] = { type = "section", label = "先填接口" }
    ui[#ui + 1] = { type = "text", value = "AI 回复用你自己的 AI 接口，给复制来的消息想几条回复。点「设置」填 API 密钥、接口地址和模型。", style = "caption" }
    ui[#ui + 1] = { type = "button", label = "设置", key = "host:settings" }
    return ui
  end
  if #cachedItems > 0 then
    ui[#ui + 1] = { type = "section", label = "回复" }
    ui[#ui + 1] = { type = "text", value = "点一条发到输入框", style = "caption" }
  elseif generating then
    -- loading 态：宿主显示"加载中..."
  else
    ui[#ui + 1] = { type = "section", label = "对方消息" }
    if lastContext ~= "" then
      ui[#ui + 1] = { type = "text", value = lastContext }
    else
      ui[#ui + 1] = { type = "text", value = "先复制对方的消息，再点 AI 回复。", style = "caption" }
    end
    if lastError ~= "" then
      ui[#ui + 1] = { type = "text", value = lastError, style = "caption" }
    end
    ui[#ui + 1] = { type = "button", label = lastError ~= "" and "重试" or "生成回复", key = "generate" }
  end
  -- 宿主保留的动作：打开这个插件的设置页
  ui[#ui + 1] = { type = "button", label = "设置", key = "host:settings" }
  return ui
end

function plugin.getPanelState(inputText)
  -- openToolPanel 时宿主传入收集的上下文（选区 > 输入框 > 剪贴板）；
  -- action 点击后的单次重拉传空串，不覆盖已有上下文。
  -- 上下文变化（用户复制了新消息）→ 旧候选/错误状态失效，回到初始态
  if inputText ~= nil and trim(inputText) ~= "" then
    local ctx = trim(inputText)
    if ctx ~= lastContext then
      cachedItems = {}
      lastError = ""
      generating = false
    end
    lastContext = ctx
  end
  return {
    items = cachedItems,
    loading = generating,
    ui = buildUi(),
  }
end

function plugin.onPanelInput(text)
  lastContext = text or ""
end

-- 调接口给 context 想几条回复。返回 items, err（err 非 nil 时 items 为 nil）
local function requestReplies(context)
  local prompt = trim(host.config.get(KEY_PROMPT) or "")
  if prompt == "" then prompt = DEFAULTS.prompt end
  prompt = prompt:gsub("{context}", function() return context end)
  local messages = {
    { role = "system", content = "你是智能回复助手。严格按格式输出：只输出一个 JSON 对象，格式为 {\"candidates\": [\"回复一\", \"回复二\"]}，不要任何其他文字。" },
    { role = "user", content = prompt },
  }
  local _, err, data = ai.chat(messages, 0.8, 60000)
  if err ~= nil and data == nil then
    host.logError(err)
    return nil, err
  end
  local items = {}
  if type(data) == "table" and type(data.choices) == "table" then
    for _, choice in ipairs(data.choices) do
      local content = type(choice) == "table" and choice.message and choice.message.content or ""
      for _, item in ipairs(parseCandidates(content)) do
        items[#items + 1] = item
      end
    end
  end
  if #items == 0 then return nil, "接口返回的格式看不懂，再试一次" end
  return items, nil
end

function plugin.onPanelAction(actionId)
  if actionId ~= "generate" then return end
  local context = trim(lastContext)
  if context == "" then
    lastError = "先复制对方的消息，再点 AI 回复。"
    return
  end
  if generating then return end

  if providerKey() == "" then
    lastError = "还没填 API 密钥：点下面的「设置」"
    return
  end

  generating = true
  lastError = ""
  cachedItems = {}

  local items, err = requestReplies(context)
  if err ~= nil then
    lastError = err
    items = {}
  end
  cachedItems = items
  generating = false
end

-- 设置页「测试接口」：拿一句示例消息走一遍完整请求，能解析出回复才算通过。nil = 成功
function plugin.testConnection()
  if providerKey() == "" then return "还没填 API 密钥" end
  local _, err = requestReplies("明天上午十点开会，你能来吗？")
  return err
end

function plugin.onPanelItemClick(itemId)
  -- 点选上屏即本次任务完成：重置面板状态，下次打开回到初始态
  -- （否则旧候选残留，新复制的消息看起来"没效果"）
  cachedItems = {}
  lastError = ""
  generating = false
end

return plugin
