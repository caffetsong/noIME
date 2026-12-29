#!/bin/bash
# run.sh WORK KEYS.tsv TAG [PROCS] [SCHEMAS]
#   One evaluation run on fresh copies of WORK/tpl4 (WORK/tpl of host_replay/cloud_setup.sh plus double_pinyin_flypy in
#   the schema list; see README.md). Output WORK/eval/out-TAG-<shard>.tsv, logs beside them.
#   PROBE_JAVA="-Dcontext.off=true ..." passes options to SentenceEvalProbe.
#   POOL=1 also writes every sentence the pause chose among, with its scores: WORK/eval/pool-TAG-<shard>.tsv (pool.py), and
#   with t9_second.onnx installed what the second model made of the best few: WORK/eval/snd-TAG-<shard>.tsv (second_sweep.py).
set -eu
work=$1; keys=$2; tag=$3; procs=${4:-4}; schemas=${5:-t9_pinyin,pinyin_14jian,rime_ice,double_pinyin_flypy}
here=$(cd "$(dirname "$0")" && pwd)
libs=$(python3 -c "import json; print(':'.join(json.load(open('$work/paths.json')).values()))")
mkdir -p "$work/eval"
for ((s = 0; s < procs; s++)); do
  (u=$(mktemp -d); rm -rf "$u"; cp -a "$work/tpl4" "$u"
   if [ -n "${POOL:-}" ]; then export CYIME_SENTENCE_DUMP="$work/eval/pool-$tag-$s.tsv"; rm -f "$CYIME_SENTENCE_DUMP"
     export CYIME_SECOND_DUMP="$work/eval/snd-$tag-$s.tsv"; rm -f "$CYIME_SECOND_DUMP"; fi
   LC_ALL=C.UTF-8 LD_LIBRARY_PATH="$libs" java -Xmx1g ${PROBE_JAVA:-} -Dfile.encoding=UTF-8 -cp "${PROBE_CLASSES:-$work/evcls}" SentenceEvalProbe \
     "${libs%%:*}" "$u" "$keys" "$work/eval/out-$tag-$s.tsv" "$schemas" "$s/$procs" > "$work/eval/log-$tag-$s" 2>&1 \
     || echo FAILED >> "$work/eval/log-$tag-$s"
   rm -rf "$u") &
done
wait
