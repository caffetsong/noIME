#!/bin/bash
# run_probe.sh TAG LIBDIR CASES MODE TEMPLATE [OUTDIR] [SCHEMA]
#   One replay on a fresh copy of a deployed user directory TEMPLATE (WORK/tpl of host_replay/cloud_setup.sh). LIBDIR: the
#   engine's library directory ("engine" in WORK/paths.json).
#   MODE plain | touch | oraclenb (see host_replay/TouchProbe.java). Output OUTDIR/out-TAG.tsv, log OUTDIR/log-TAG.
#   SCHEMA: rime_ice (default) or double_pinyin_flypy (TEMPLATE's schema list must hold it; CASES in its letters).
set -eu
t=$1; lib=$2; c=$3; m=$4; tpl=$5; out=${6:-.}; schema=${7:-rime_ice}
here=$(cd "$(dirname "$0")" && pwd)
u=$(mktemp -d); rm -rf "$u"; cp -a "$tpl" "$u"
nb=$(python3 -I "$here/sim.py" neighbors "$here/geom.json")
LC_ALL=C.UTF-8 LD_LIBRARY_PATH="$lib" java -Xmx2g -Dfile.encoding=UTF-8 -cp "${PROBE_CLASSES:?set PROBE_CLASSES}" \
  TouchProbe "$lib" "$u" "$c" "$out/out-$t.tsv" "$nb" "$m" "$schema" > "$out/log-$t" 2>&1 || echo "FAILED" >> "$out/log-$t"
rm -rf "$u"
