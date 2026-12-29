--[[
  CyIME：中文拼音打希腊字母名出希腊字母（开关 cyime_greek_letters，默认关；别人请求，手机自带输入法有）。
  整段输入正好是一个字母名（xita、pi、alpha、afa）时，在第 3 个候选的位置插入小写和大写字母（θ Θ），
  前两个候选不动（pi 仍是 批 皮 在前），后面的词往后挪两位。只看整段：xitai、pinyin 不出。
  怎么认字母名：
  - 输入全是小写字母（26 键全拼、双拼、九键在左栏选定的拼音、14 键侧滑的精确字母）：直接按输入比对；
  - 九键数字、14 键合并键：按第一个候选的拼音注释（spelling_hints）比对，9482 第一个是 西塔（xi ta）就出 θ；
    74 第一个是 是（shi）就不出，要 π 在左栏选 pi；
  - 双拼（方案带 cyime_rare_double_pinyin）：再按第一个候选的拼音（preedit_format 换成全拼）比对，ljmuda 也出 λ；
    编码显示双拼键时 preedit_format 是空的，按抄出的 cyime_double_pinyin_reading 换。
  开关关着时 tags_match 返回 false，Rime 整个跳过这个滤镜，不碰候选、不进 Lua 循环。
--]]
local OPTION = "cyime_greek_letters"
local POSITION = 3

-- 小写、大写、名字。英文名加常见中文读音的拼音；单音节的中文读音（派 pai、套 tao、肉 rou、凯 kai、纽 niu、缪 miu）
-- 是常打的字，不收，免得打这些字总多出希腊字母。
local LETTERS = {
  { "α", "Α", "alpha alfa afa aerfa" },
  { "β", "Β", "beta beita" },
  { "γ", "Γ", "gamma gama jiama" },
  { "δ", "Δ", "delta deerta dierta" },
  { "ε", "Ε", "epsilon yipuxilong aipuxilong" },
  { "ζ", "Ζ", "zeta jieta" },
  { "η", "Η", "eta yita aita" },
  { "θ", "Θ", "theta xita" },
  { "ι", "Ι", "iota yueta yaota" },
  { "κ", "Κ", "kappa kapa" },
  { "λ", "Λ", "lambda lamda lanmuda lamuda lanbuda" },
  { "μ", "Μ", "mu" },
  { "ν", "Ν", "nu" },
  { "ξ", "Ξ", "xi kexi ksi" },
  { "ο", "Ο", "omicron aomikerong" },
  { "π", "Π", "pi" },
  { "ρ", "Ρ", "rho" },
  { "σ", "Σ", "sigma xigema" },
  { "τ", "Τ", "tau" },
  { "υ", "Υ", "upsilon yupuxilong" },
  { "φ", "Φ", "phi fai" },
  { "χ", "Χ", "chi" },
  { "ψ", "Ψ", "psi puxi" },
  { "ω", "Ω", "omega oumijia aomijia oumiga" },
}

local NAMES = {}
for _, row in ipairs(LETTERS) do
  for name in row[3]:gmatch("%l+") do NAMES[name] = row end
end

-- 四个字母以上的希腊字母英文名在九键（数字编码）和 14 键（大写合并键编码）上也能直接认出（beta=2382 出 β Β，
-- gamma=42662 出 γ Γ）；2–3 字母短名（pi/mu/nu/xi/tau）与中文谐音（xita=9482 与「其他」重码）仍只按首选读音比对。
local T9_DIGITS = "22233344455566677778889999"
local K14_KEYS = "ABCDEDGGUJJlmBOOQEATUCQZTZ"
local MERGED_ENGLISH_NAMES = {
  "alpha", "alfa", "beta", "gamma", "delta", "epsilon", "zeta", "theta",
  "iota", "kappa", "lambda", "lamda", "omicron", "sigma", "upsilon", "omega",
}
local T9_CODES = {}
local K14_CODES = {}
for _, name in ipairs(MERGED_ENGLISH_NAMES) do
  local row = NAMES[name]
  if row then
    local t9, k14 = {}, {}
    for i = 1, #name do
      local idx = name:byte(i) - 96
      t9[i] = T9_DIGITS:sub(idx, idx)
      k14[i] = K14_KEYS:sub(idx, idx)
    end
    T9_CODES[table.concat(t9)] = row
    K14_CODES[table.concat(k14)] = row
  end
end

-- 去掉音节分隔（空格、'），全是小写字母时返回，否则 nil。
local function key_of(text)
  if not text or text == "" then return nil end
  local key = text:gsub("[%s']", "")
  return key:match("^%l+$")
end

local function lookup(text)
  local key = key_of(text)
  return key and NAMES[key]
end

local function lookup_merged(typed)
  if not typed or #typed < 4 then return nil end
  if typed:match("^[2-9]+$") then return T9_CODES[typed] end
  if typed:match("^[A-Zlm]+$") and typed:find("[A-Z]") then return K14_CODES[typed] end
  return nil
end

local function init(env)
  local config = env.engine.schema.config
  env.greek_double_pinyin = config:get_bool("cyime_rare_double_pinyin") == true
  -- 「编码显示双拼键」开着时编码显示规则是空的，候选的 preedit 就是双拼键；设置把原来的规则抄在
  -- cyime_double_pinyin_reading，按它换回全拼再比对（SpellingPatches.rawPreeditLines）。
  local rules = env.greek_double_pinyin and config:get_list("cyime_double_pinyin_reading")
  if rules and rules.size > 0 then
    env.greek_reading = Projection()
    env.greek_reading:load(rules)
  end
end

local function reading(env, preedit)
  if env.greek_reading and preedit and preedit ~= "" then return env.greek_reading:apply(preedit, true) end
  return preedit
end

local function tags_match(seg, env)
  return env.engine.context:get_option(OPTION)
end

local function filter(input, env)
  local context = env.engine.context
  local seg = context.composition:back()
  if not seg then
    for cand in input:iter() do yield(cand) end
    return
  end
  local typed = context.input:sub(seg.start + 1, seg._end)
  local row = (typed:match("^[%l']+$") and lookup(typed)) or lookup_merged(typed)
  local index = 0
  local function emit()
    yield(Candidate("greek", seg.start, seg._end, row[1], ""))
    yield(Candidate("greek", seg.start, seg._end, row[2], ""))
    row = nil
  end
  for cand in input:iter() do
    index = index + 1
    if index == 1 and not row and cand._end == seg._end then
      row = lookup(cand.comment) or (env.greek_double_pinyin and lookup(reading(env, cand.preedit))) or nil
    end
    if row and index == POSITION then emit() end
    yield(cand)
  end
  if row then emit() end
end

return { init = init, func = filter, tags_match = tags_match }
