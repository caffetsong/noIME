--[[
  CyIME：生僻字排在同读音单字之后（12-14，椛：手写写得出，拼音在 14 键打 GUA 要翻到第 208 个）。
  cyime_rare_chars.lua 在有这个过滤器的方案里不直接出生僻字，按读音交过来（STASH）。这里照常往下传主词库的候选，
  传到某个读音最少见的规范字（cyime_rare_anchor.txt，构建时按 8105 字频算）时，把这个读音的生僻字接在它后面；
  主词库里没等到的读音（黁 nun 这类主词库没有的读音、被过滤掉的字）照旧排在同样长的候选最后、只占开头几个键的候选前面。
  只看排在前面的候选，不往后多读：
  候选栏要几个就读几个，开关关着或这一段没有生僻字时原样传过去。
  所有布局一样（26 键、双拼、14 键、九键、注音，自建布局的方案也一样），哪个方案的过滤器里有它就按这个排。
--]]
local rare = require("cyime_rare_chars")

local ANCHOR_FILE = "/cyime_rare_anchor.txt"
local anchor_of  -- 规范字 → { 读音… }（这个字是这些读音里最少见的规范字）
local function anchors()
  if anchor_of then return anchor_of end
  anchor_of = {}
  for _, dir in ipairs({ rime_api.get_shared_data_dir(), rime_api.get_user_data_dir() }) do
    local f = io.open(dir .. ANCHOR_FILE, "r")
    if f then
      for line in f:lines() do
        local code, text = line:match("^(%l+)\t(.+)$")
        if code then
          local list = anchor_of[text]
          if not list then list = {}; anchor_of[text] = list end
          list[#list + 1] = code
        end
      end
      f:close()
      break
    end
  end
  return anchor_of
end

local function filter(translation, env)
  local ctx = env.engine.context
  local seg = ctx.composition:back()
  local stash = rare.STASH[env.engine.schema.schema_id]
  local key = seg and rare.stash_key(env.engine.schema.schema_id, seg.start, ctx.input:sub(seg.start + 1, seg._end))
  if not stash or stash.key ~= key or #stash.order == 0 then
    for cand in translation:iter() do yield(cand) end
    return
  end
  local by_anchor = anchors()
  local done = {}
  local function flush(reading)
    if done[reading] then return end
    done[reading] = true
    for _, cand in ipairs(stash.by_reading[reading] or {}) do yield(cand) end
  end
  -- 九键、14 键（t9/pieces_by_rest，2026-12-25）：只占开头几个键的词不再长的在前，短的一来不等于长的都出完了，所以那几个键的
  -- 生僻字只等自己的规范字，等不到的排最后；占满整段的照旧先出。
  local mixed = env.engine.schema.config:get_bool("t9/pieces_by_rest")
  -- 生僻字占的键比这个候选多（整段的字，后面来的是只占开头几个键的字和词）：还没接上的先出，和原来一样长的在前。
  local function flush_longer(_end)
    for _, reading in ipairs(stash.order) do
      local list = stash.by_reading[reading]
      if not done[reading] and list[1] and list[1]._end > _end and (not mixed or list[1]._end >= seg._end) then flush(reading) end
    end
  end
  for cand in translation:iter() do
    flush_longer(cand._end)
    yield(cand)
    local readings = by_anchor[cand.text]
    if readings then
      for _, reading in ipairs(readings) do
        if stash.by_reading[reading] then flush(reading) end
      end
    end
  end
  for _, reading in ipairs(stash.order) do flush(reading) end
end

return { func = filter }
