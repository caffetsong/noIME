"""The Sentence Eval workflow's steps (.github/workflows/sentence-eval.yml), driven by request.json:

    {"half": "tune", "every": 4, "shards": 2, "schemas": "t9_pinyin,pinyin_14jian", "list": 30,
     "runs": [{"tag": "base", "ref": "<commit>"},                 first run = the one the others are compared with
              {"tag": "wide", "ref": "HEAD", "set": {"t9_pinyin": {"t9/display_sentences": "0"}}}]}

"ref" is a commit, branch or HEAD (the pushed commit). "set" changes scalar keys of a schema before it is deployed.
"files" replaces model files of the user directory with others of the public models release, {"t9_rerank.onnx": "t9_rerank-r6-pro.onnx"}
(or of the folder CYIME_LOCAL_MODELS, for models trained in the same run). "models_run": <run id> takes the model-* attachments
of that run of this repository (Rerank Context) into that folder; "models_pattern" names other attachments (Second Opinion: "second-0").
"pool": true keeps every sentence the pause chose among with its scores and prints what other weights would have chosen (pool.py).
"fuzzy": "z_zh,c_ch" turns these 模糊音 groups on as the settings page does, "accent": "flat" types the clauses as someone with that
accent would (fuzzy.py); both belong to a run.
"env" and "java" give environment variables and -D options to the engine. "half": "final" is for before/after numbers only.
"cases": "context-cases.tsv" types the clauses of build_context_set.py after the text before them.
"cases": "shorthand-cases.tsv", "short": true: common words typed by their initials (build_shorthand_set.py).
"learn": 900 with "sets": [{"cases": "stream-cases.tsv", "half": "review", "start": 0, "then": "stream-cases.tsv:daily:300"}] takes one set
to a machine ("shards" = how many) instead of "half" of cases.tsv; see build_stream_set.py.
"learn": 900 types that many sentences in order with learning on (learning_stream/stream.py) and compares "pairs" of tags; a run
with "mixed": true has 中英混输 on.
"touch": [{"schema": "t9_pinyin", "mode": "slip"}, ...] types the sentences of "cases" with a simulated finger instead
(touch_sim/README.md): one entry a machine ("shards" is their number), "mode" clean | slip | wrong | drop | extra | swap, "args" more arguments for
gen_merged.py / gen2.py, "half", "every" and "from" as wanted; every run gets the same taps. "points": "plain" keeps them from the engine, as a physical keyboard does.
"dump": true prints keys.tsv, out-*.tsv and pool-*.tsv tar.zst-compressed in base64 lines "DUMP <line>" at the end of the
score step's log, for offline work where the run's attachments cannot be downloaded.

    python3 -I ci.py plan REQUEST SHA | eval REQUEST WORK SHARD OUT SHA | score REQUEST OUT
"""
import json
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fuzzy  # noqa: E402

HERE = Path(__file__).resolve().parent


def plan(request, sha):
    refs = {}
    for run in request["runs"]:
        ref = run.get("ref", "HEAD")
        refs.setdefault(sha if ref == "HEAD" else ref, f"e{len(refs)}")
    engines = [{"name": name, "ref": ref} for ref, name in refs.items()]
    # Every run of a shard on one machine: the sentence model's integer arithmetic differs a little between CPUs, enough
    # to change a few sentences in a thousand.
    evals = [{"shard": shard} for shard in range(request.get("shards", 1))]
    print("engines=" + json.dumps(engines))
    print("models_run=" + str(request.get("models_run", "")))
    print("models_pattern=" + request.get("models_pattern", "model-*"))
    print("evals=" + json.dumps(evals))


def set_key(text, key, value):
    """Set one scalar (block/key or block/sub/key) of a schema's YAML text, keeping every other line."""
    *blocks, leaf = key.split("/")
    lines, at, end = text.split("\n"), 0, None
    for depth, block in enumerate(blocks):
        at = next(i for i in range(at, len(lines)) if re.match(rf"{'  ' * depth}{re.escape(block)}:\s*(#.*)?$", lines[i])) + 1
    indent = "  " * len(blocks)
    end = next((i for i in range(at, len(lines)) if lines[i].strip() and not lines[i].lstrip().startswith("#")
                and not lines[i].startswith(indent)), len(lines))
    for i in range(at, end):
        if re.match(rf"{indent}{re.escape(leaf)}:", lines[i]):
            lines[i] = f"{indent}{leaf}: {value}"
            break
    else:
        lines.insert(at, f"{indent}{leaf}: {value}")
    return "\n".join(lines)


def evaluate(request, work, shard, out, sha):
    print(subprocess.run("lscpu | grep 'Model name'", shell=True, capture_output=True, text=True).stdout.strip(), flush=True)
    refs = {}
    for run in request["runs"]:
        ref = run.get("ref", "HEAD")
        engine = refs.setdefault(sha if ref == "HEAD" else ref, f"e{len(refs)}")
        evaluate_run(request, work, run, engine, shard, out)


def engine_file(engine):
    """The engine a run uses. download-artifact puts each in engine-<name>/, but a single one straight in the folder."""
    path = Path(f"/home/runner/engines/engine-{engine}/engine.tar.zst")
    return str(path if path.exists() else Path("/home/runner/engines/engine.tar.zst"))


def evaluate_run(request, work, run, engine, shard, out):
    tag = run["tag"]
    work, out = Path(work), Path(out)
    shutil.rmtree(work, ignore_errors=True)
    work.mkdir(parents=True)
    out.mkdir(parents=True, exist_ok=True)
    subprocess.check_call(["tar", "-I", "zstd", "-xf", engine_file(engine), "-C", str(work)])
    cases = work / "cases-first"
    cases.mkdir()
    subprocess.check_call(["tar", "-I", "zstd", "-xf", engine_file("e0"), "-C", str(cases), "eval"])
    keys = work / "keys.tsv"
    subprocess.check_call([sys.executable, "-I", str(HERE / "keys.py"), str(cases / "eval" / request.get("cases", "cases.tsv")), str(keys),
                           "--half", request.get("half", "tune"), "--every", str(request.get("every", 1))]
                          + (["--short"] if request.get("short") else []))
    lines = keys.read_text(encoding="utf-8").split("\n")
    head, rows = lines[0], [x for x in lines[1:] if x]
    keys.write_text("\n".join([head] + rows[int(shard)::request.get("shards", 1)]) + "\n", encoding="utf-8")
    (out / "keys.tsv").write_text("\n".join(lines), encoding="utf-8")
    if run.get("accent"):
        typed = work / "keys-accent.tsv"
        fuzzy.accent(keys, typed, run["accent"])
        keys = typed
    if run.get("fuzzy"):
        fuzzy.patch(work / "tpl4", run["fuzzy"], request["schemas"])
        for schema in request["schemas"].split(","):
            (work / "tpl4/build" / (schema + ".schema.yaml")).unlink(missing_ok=True)
    for schema, values in run.get("set", {}).items():
        path = work / "tpl4" / (schema + ".schema.yaml")
        text = path.read_text(encoding="utf-8")
        for key, value in values.items():
            text = set_key(text, key, value)
        path.write_text(text, encoding="utf-8")
        built = work / "tpl4/build" / (schema + ".schema.yaml")
        built.unlink(missing_ok=True)
    for name, asset in run.get("files", {}).items():
        path = work / "models" / asset
        local = Path(os.environ.get("CYIME_LOCAL_MODELS", "/nonexistent")) / asset  # trained in the same run
        if not path.exists() and local.exists():
            shutil.copyfile(local, path)
        if not path.exists():
            subprocess.check_call(["curl", "-fsSL", "--retry", "5", "--retry-all-errors", "-o", str(path), "https://github.com/Cyletix/CyIME/releases/download/models/" + asset])
        (work / "tpl4" / name).unlink(missing_ok=True)
        (work / "tpl4" / name).symlink_to(path)
    libs = ":".join(json.loads((work / "paths.json").read_text(encoding="utf-8")).values())
    env = dict(os.environ, LC_ALL="C.UTF-8", LD_LIBRARY_PATH=libs, **run.get("env", {}), POOL="1" if run.get("pool") else "")
    if run.get("set") or run.get("fuzzy"):  # deploy again with the changed schemas
        subprocess.check_call(["java", "-Dfile.encoding=UTF-8", "-Ddeploy.only=true", "-cp", str(work / "evcls"), "SentenceEvalProbe",
                               libs.split(":")[0], str(work / "tpl4"), "", "", "", "0/1"], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for schema in request["schemas"].split(",") if run.get("fuzzy") else []:
            assert "fuzz/" + fuzzy.GROUPS[run["fuzzy"].split(",")[0]][0] in (work / "tpl4/build" / (schema + ".schema.yaml")).read_text(encoding="utf-8"), schema
        for schema, values in run.get("set", {}).items():
            built = (work / "tpl4/build" / (schema + ".schema.yaml")).read_text(encoding="utf-8")
            for key, value in values.items():
                assert re.search(rf"^\s*{re.escape(key.split('/')[-1])}: \"?{re.escape(str(value))}\"?\s*$", built, re.M), (schema, key, value)
    env["JAVA_TOOL_OPTIONS"] = " ".join(f"-D{k}={v}" for k, v in run.get("java", {}).items())
    if request.get("learn"):  # 边打边学（learning_stream/stream.py）：每个布局一份，按顺序打，不分片
        subprocess.check_call([sys.executable, "-I", str(HERE.parent / "learning_stream/stream.py"), "run", str(work), str(out / tag)]
                              + (["--half", request.get("half", "tune")] if "sets" not in request else
                                 [x for k, v in request["sets"][int(shard)].items() for x in ("--" + k, str(v))])
                              + ["--n", str(request["learn"]), "--layouts", request["schemas"], "--learn-only"]
                              + (["--mixed"] if run.get("mixed") else []), env=env)
        for path in (out / tag).glob("learn-*.tsv"):
            path.rename(out / f"learn-{shard}-{tag}-{path.name[6:]}")
        return
    if request.get("touch"):
        touch_run(request, work, cases / "eval", request["touch"][int(shard)], shard, tag, out, env)
        return
    procs = os.cpu_count()
    subprocess.check_call(["bash", str(HERE / "run.sh"), str(work), str(keys), f"{tag}-{shard}", str(procs), request.get("schemas", "t9_pinyin,pinyin_14jian")], env=env)
    for path in sorted((work / "eval").glob(f"out-{tag}-{shard}-*.tsv")) + sorted((work / "eval").glob(f"pool-{tag}-{shard}-*.tsv")) + sorted((work / "eval").glob(f"snd-{tag}-{shard}-*.tsv")):
        (out / path.name).write_bytes(path.read_bytes())
    logs = [p.read_text(encoding="utf-8", errors="replace") for p in sorted((work / "eval").glob(f"log-{tag}-{shard}-*"))]
    if any("FAILED" in x for x in logs):
        print("\n".join(x[-3000:] for x in logs))
        raise SystemExit("probe failed")


def touch_run(request, work, sets, entry, shard, tag, out, env):
    """One layout and one kind of finger (touch_sim/), split over the machine's cores."""
    sim, schema = HERE.parent / "touch_sim", entry["schema"]
    rows = [x.split("\t") for x in (sets / request.get("cases", "cases.tsv")).read_text(encoding="utf-8").split("\n")[1:] if x]
    rows = [r for r in rows if r[1] == entry.get("half", request.get("half", "tune"))][entry.get("from", 0)::entry.get("every", request.get("every", 1))]
    source, taps = work / "touch-source.tsv", out / f"touch-{shard}-cases.tsv"
    double = schema.startswith("double_pinyin_flypy")
    if double:
        sys.path.insert(0, str(HERE))
        from keys import flypy
    lines = []
    for r in rows:
        keys = [flypy(s) if double else s for s in r[4].split("'")]
        if None not in keys: lines.append(f"{r[0]}\t{''.join(keys)}\t{r[3]}\n")
    source.write_text("".join(lines), encoding="utf-8")
    layout = {"t9_pinyin": "t9", "pinyin_14jian": "k14", "double_pinyin_flypy_14jian": "k14"}.get(schema)
    subprocess.check_call([sys.executable, "-I", str(sim / ("gen_merged.py" if layout else "gen2.py"))] + ([layout] if layout else [])
                          + [str(source), str(taps), entry["mode"]] + entry.get("args", []))
    subprocess.check_call(["javac", "-encoding", "UTF-8", "-cp", str(work / "evcls"), "-d", str(work / "evcls"),
                           str(HERE.parent / "host_replay/MergedTouchProbe.java")])
    lines, procs = taps.read_text(encoding="utf-8").splitlines(True), []
    for i in range(os.cpu_count()):
        part = work / f"touch-part-{i}.tsv"
        part.write_text("".join(lines[i::os.cpu_count()]), encoding="utf-8")
        procs.append(subprocess.Popen(["bash", str(sim / "run_merged.sh"), str(work), f"{tag}-{i}", str(part), schema, entry.get("points", "touch")],
                                      env=dict(env, PROBE_CLASSES=str(work / "evcls"), TPL=str(work / "tpl4"), NEAR="-")))
    for p in procs: p.wait()
    logs = [(work / f"touch/log-{tag}-{i}").read_text(encoding="utf-8", errors="replace") for i in range(len(procs))]
    if any("FAILED" in x for x in logs):
        print("\n".join(x[-3000:] for x in logs))
        raise SystemExit("probe failed")
    (out / f"touch-{shard}-{tag}.tsv").write_text("".join((work / f"touch/out-{tag}-{i}.tsv").read_text(encoding="utf-8") for i in range(len(procs))), encoding="utf-8")


def score(request, out):
    out, runs = Path(out), request["runs"]
    if request.get("touch"):
        for shard, entry in enumerate(request["touch"]):
            print(f"== {json.dumps(entry, ensure_ascii=False)}", flush=True)
            path = {r["tag"]: out / f"touch-{shard}-{r['tag']}.tsv" for r in runs}
            done = [f"{t}={p}" for t, p in path.items() if p.exists()]
            if done:
                subprocess.check_call([sys.executable, "-I", str(HERE.parent / "touch_sim/summary.py"), str(out / f"touch-{shard}-cases.tsv")] + done
                                      + ["--list", str(request.get("list", 10))])
        return
    if request.get("learn"):
        for pair, schema, shard in ((p, s, k) for p in request["pairs"] for k in range(request.get("shards", 1)) for s in request["schemas"].split(",")):
                if not all((out / f"learn-{shard}-{tag}-{schema}.tsv").exists() for tag in pair):
                    print(f"== 没有结果 {pair} {schema} {shard}")
                    continue
                print(f"== {pair[0]} → {pair[1]}  {schema}  {json.dumps(request['sets'][shard]) if 'sets' in request else ''}", flush=True)
                subprocess.check_call([sys.executable, "-I", str(HERE.parent / "learning_stream/stream.py"), "compare", "-v"]
                                      + [str(out / f"learn-{shard}-{tag}-{schema}.tsv") for tag in pair])
        return
    files = {r["tag"]: sorted(str(p) for p in out.glob("out-*.tsv") if re.fullmatch(rf"out-{re.escape(r['tag'])}-\d+-\d+\.tsv", p.name)) for r in runs}
    tool, keys = [sys.executable, "-I", str(HERE / "score.py")], str(out / "keys.tsv")
    for r in runs:
        print(f"== {r['tag']}  {r.get('ref', 'HEAD')}  {json.dumps(r.get('set', {}), ensure_ascii=False)}", flush=True)
        if files[r["tag"]]:
            subprocess.check_call(tool + ["summary", keys] + files[r["tag"]])
            status = {}
            for path in files[r["tag"]]:
                for line in open(path, encoding="utf-8"):
                    s = line.rstrip("\n").split("\t")[-1]
                    s = next((p for p in re.split(r"[;, ]", s) if p.startswith("sentence=")), s)
                    status[s] = status.get(s, 0) + 1
            print("  打分状态", status, flush=True)
        pools = sorted(str(p) for p in out.glob(f"pool-{r['tag']}-*.tsv"))
        if pools and files[r["tag"]]:
            subprocess.check_call([sys.executable, "-I", str(HERE / "pool.py"), keys, ",".join(files[r["tag"]]), ",".join(pools)])
    for r in runs[1:]:
        if files[runs[0]["tag"]] and files[r["tag"]]:
            print(f"== {runs[0]['tag']} → {r['tag']}", flush=True)
            subprocess.check_call(tool + ["compare", keys, ",".join(files[runs[0]["tag"]]), ",".join(files[r["tag"]]), "--list", str(request.get("list", 20))])
    if request.get("dump"):
        import base64
        blob = subprocess.run(["tar", "-I", "zstd -19", "-cf", "-", "-C", str(out), "."], check=True, capture_output=True).stdout
        text = base64.b64encode(blob).decode()
        print(f"DUMP-BEGIN {len(blob)}", flush=True)
        for i in range(0, len(text), 16000):
            print("DUMP " + text[i:i + 16000])
        print("DUMP-END", flush=True)


if __name__ == "__main__":
    command, path, *rest = sys.argv[1:]
    {"plan": plan, "eval": evaluate, "score": score}[command](json.loads(Path(path).read_text(encoding="utf-8")), *rest)
