#!/bin/bash
# run_merged.sh WORK TAG CASES SCHEMA MODE [OPTION...]
#   One replay of gen_merged.py cases on a fresh copy of WORK/tpl4 (or WORK/tpl), pause included. WORK: host_replay/cloud_setup.sh.
#   MODE plain | touch. Output WORK/touch/out-TAG.tsv, log WORK/touch/log-TAG. LIB=<library dir> compares another engine, TPL=<dir>
#   another deployed directory.
#   PROBE_CLASSES: compiled RimeEngine + MergedTouchProbe (default WORK/tcls).
set -eu
work=$1; tag=$2; cases=$3; schema=$4; mode=$5; shift 5
here=$(cd "$(dirname "$0")" && pwd)
libs=$(python3 -c "import json; print(':'.join(json.load(open('$work/paths.json')).values()))")
[ -z "${LIB:-}" ] || libs=$LIB:${libs#*:}
tpl=$work/tpl; [ "${schema#double}" = "$schema" ] || tpl=$work/tpl4; tpl=${TPL:-$tpl}
case $schema in
  pinyin_14jian|double_pinyin_flypy_14jian) near=$(python3 -I "$here/gen_merged.py" neighbors k14);;
  t9_pinyin) near=${NEAR:-$(python3 -I "$here/gen_merged.py" neighbors t9)};;
  *) near=${PREFIX:-}$(python3 -I "$here/sim.py" neighbors "$here/geom.json");;
esac
mkdir -p "$work/touch"; u=$(mktemp -d); rm -rf "$u"; cp -a "$tpl" "$u"
LC_ALL=C.UTF-8 LD_LIBRARY_PATH="$libs" java -Xmx1g -Dfile.encoding=UTF-8 -cp "${PROBE_CLASSES:-$work/tcls}" MergedTouchProbe \
  "${libs%%:*}" "$u" "$cases" "$work/touch/out-$tag.tsv" "$schema" "$near" "$mode" "$@" > "$work/touch/log-$tag" 2>&1 || echo FAILED >> "$work/touch/log-$tag"
rm -rf "$u"
