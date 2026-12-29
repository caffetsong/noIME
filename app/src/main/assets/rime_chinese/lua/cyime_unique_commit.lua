-- 五笔「四码唯一自动上屏」（speller/auto_select）只看码表里的字词（12-14）。
-- 引擎按候选栏里有几个候选判断唯一；五笔接上「中文输出」（表情、符号名、化学式）以后，跟在词后面的派生候选
-- （温泉 后面的 ♨️）也算一个，8000 个唯一四码里 178 个不再在第 4 码自动上屏，要多按一下。
-- 这里在打字母改了编码以后补上：编码打满 max_code_length、首选是码表字词、码表对这串编码只有它一个 → 上屏，
-- 和没有这些开关时一样（繁体五笔里转出两种写法的仍停住，见 has_script_variant）。只管刚打的字母（退格退回 4 码不上屏），也只在方案本来就开了 auto_select 时生效。

local kNoop = 2

local function is_table_entry(cand)
  local genuine = cand:get_genuine()
  return genuine.type == "table" or genuine.type == "user_table"
end

-- 码表本身（不经过任何过滤器）对这串编码只给一个字词，就是首选：和没有这些开关时引擎判断的一样。
-- 不能只看候选栏：码表自己带的表情（wubi86 的 壁虎 🦎）和表情开关给的 🦎 被去重合成一个，看着像派生的，其实是码表的第二个候选。
local function table_unique(env, ctx, seg, first)
  if not env.table then return false end
  local translation = env.table:query(ctx.input, seg)
  if not translation then return false end
  local seen, count = {}, 0
  for cand in translation:iter() do
    if not seen[cand.text] then
      seen[cand.text] = true
      count = count + 1
      if count > 1 then return false end
    end
  end
  return count == 1 and seen[first:get_genuine().text] == true
end

-- 全是汉字的字串（繁简异体 搜/蒐 这类）。
local function han_only(text)
  for _, code in utf8.codes(text) do
    if not ((code >= 0x3400 and code <= 0x9FFF) or (code >= 0x20000 and code <= 0x3FFFF) or
        (code >= 0xF900 and code <= 0xFAFF)) then return false end
  end
  return true
end

-- 候选栏里由首选派生的另一种汉字写法（繁体五笔 搜 → 搜、蒐 一对多）算第二个候选：没有这些开关时它就让编码停住等选。
-- 表情、符号名、化学式、时间日期不是汉字，不算。
local function has_script_variant(menu, first)
  local text = first.text
  local n = menu:prepare(32)
  for i = 1, n - 1 do
    local other = menu:get_candidate_at(i)
    if other.text ~= text and utf8.len(other.text) == utf8.len(text) and han_only(other.text) then return true end
  end
  return false
end

local function init(env)
  local config = env.engine.schema.config
  env.max = config:get_bool("speller/auto_select") and (config:get_int("speller/max_code_length") or 0) or 0
  env.typed = false
  if env.max <= 0 then return end
  -- 同一个码表再开一个只用来查的翻译器；它不学习（用户词频、造词只由方案自己的翻译器记）。
  env.table = Component.TableTranslator(env.engine, "translator", "table_translator")
  if env.table then env.table.memorize_callback = function() return true end end
  env.conn = env.engine.context.update_notifier:connect(function(ctx)
    if not env.typed then return end
    env.typed = false
    local input = ctx.input
    if #input ~= env.max or not input:match("^%l+$") or not ctx:has_menu() then return end
    local seg = ctx.composition:back()
    local first = seg and seg:get_selected_candidate()
    if not first or first.start ~= 0 or first._end ~= #input or not is_table_entry(first) then return end
    -- 候选栏只有一个时引擎自己会上屏；有两个以上、码表却只有这一个，才由这里上屏。
    if seg.menu:prepare(2) >= 2 and table_unique(env, ctx, seg, first) and not has_script_variant(seg.menu, first) then
      ctx:confirm_current_selection()
    end
  end)
end

local function func(key, env)
  env.typed = false
  if env.max <= 0 or key:release() or key:ctrl() or key:alt() then return kNoop end
  local ch = key.keycode
  env.typed = ch >= 0x61 and ch <= 0x7a
  return kNoop
end

local function fini(env)
  if env.conn then env.conn:disconnect() end
end

return { init = init, func = func, fini = fini }
