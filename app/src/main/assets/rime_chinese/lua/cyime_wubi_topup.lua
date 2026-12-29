-- 五笔拼音混输：打满 4 码后接着打字母，先把 4 码的五笔首选上屏（#590 #631）。
-- 纯五笔靠 speller/max_code_length: 4 顶屏；混输方案不能这么设，拼音会超过 4 个字母（zhuang），
-- 所以只在这两件事都成立时顶屏：
--   1. 已经打了 4 码，首选是五笔码表里的字词（不是拼音反查出来的），正好占满这 4 码；
--   2. 加上这个字母以后拼不成拼音（按完整音节拆，最后一个音节可以只打了开头）。
-- 例：wqvb + k → 「你好」上屏，k 接着打；niha + o 是 ni hao 的开头，不顶屏。

local syllables = {}
for s in ([[
a ai an ang ao ba bai ban bang bao bei ben beng bi bian biang biao bie bin bing bo bu ca cai can cang cao ce cei cen ceng
cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu
cuan cui cun cuo da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo e ei
en eng er fa fan fang fei fen feng fiao fo fou fu ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui
gun guo ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo ji jia jian jiang jiao jie
jin jing jiong jiu ju juan jue jun ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo
la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lue lun luo lv lve ma mai
man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu na nai nan nang nao ne nei nen neng ni nian
niang niao nie nin ning niu nong nou nu nuan nue nun nuo nv nve o ou pa pai pan pang pao pei pen peng pi pian piao
pie pin ping po pou pu qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun ran rang rao re ren reng ri
rong rou ru rua ruan rui run ruo sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng shi
shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo ta tai tan tang tao te tei teng ti tian
tiao tie ting tong tou tu tuan tui tun tuo wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao xie xin xing
xiong xiu xu xuan xue xun ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun za zai zan zang zao ze zei zen
zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong
zou zu zuan zui zun zuo
]]):gmatch("%a+") do syllables[s] = true end

-- 每个音节的所有开头（拼最后一个没打完的音节用）。
local prefixes = {}
for s in pairs(syllables) do
  for i = 1, #s do prefixes[s:sub(1, i)] = true end
end

-- text 能不能拆成「若干完整音节 + 最后一个音节的开头」。
local function pinyin_prefix(text)
  local n = #text
  local ok = { [0] = true }
  for start = 0, n - 1 do
    if ok[start] then
      for len = 1, math.min(6, n - start) do
        local piece = text:sub(start + 1, start + len)
        if start + len == n and prefixes[piece] then return true end
        if syllables[piece] then ok[start + len] = true end
      end
    end
  end
  return false
end

local function is_table_entry(cand)
  local genuine = cand:get_genuine()
  return genuine.type == "table" or genuine.type == "user_table"
end

local kNoop = 2

local function processor(key, env)
  if key:release() or key:ctrl() or key:alt() then return kNoop end
  local ch = key.keycode
  if ch < 0x61 or ch > 0x7a then return kNoop end
  local ctx = env.engine.context
  local input = ctx.input
  if #input ~= 4 or not input:match("^%l+$") or not ctx:has_menu() then return kNoop end
  local cand = ctx:get_selected_candidate()
  if not cand or cand.start ~= 0 or cand._end ~= 4 or not is_table_entry(cand) then return kNoop end
  if pinyin_prefix(input .. string.char(ch)) then return kNoop end
  ctx:commit()
  return kNoop
end

return processor
