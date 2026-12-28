#!/usr/bin/env python3
"""规划B R2 并集考卷入口：subcommand = static | unit | size | probe | ci | selftest
无实测数据一律 FAIL；不做假通过。
"""
import argparse, glob, json, os, re, subprocess, sys, tempfile, shutil

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))

def static(root):
    script = os.path.join(os.path.dirname(os.path.abspath(__file__)), "silk_exam/selfcheck_sm.py")
    r = subprocess.run([sys.executable, script, "--root", root], capture_output=True, text=True)
    rows = []
    for l in r.stdout.splitlines():
        m = re.match(r"\[(PASS|FAIL)\] (\S+) (.*) :: (.*)", l)
        if m: rows.append({"id": m.group(2), "status": m.group(1), "name": m.group(3), "evidence": m.group(4)})
    # B 图 C 组补充静态串
    def rd(rel):
        try: return open(os.path.join(root, rel), encoding="utf-8").read()
        except Exception: return ""
    ui = "app/src/main/kotlin/com/olbyine/music/ui"
    bchecks = [
        ("C-03", "PlayerSheet else sheetReleaseClose(sheet.value) 保留", "else sheetReleaseClose(sheet.value)" in rd(ui+"/PlayerSheet.kt")),
        ("C-06", "LibraryUi 转场态三串", all(x in rd(ui+"/LibraryUi.kt") for x in ["transition.currentState != transition.targetState", "LocalPageTransitionActive provides", "PAGE_TRANSITION_GATING_ENABLED"])),
        ("C-18", "OverscrollLayers 权重常量", all(x in rd(ui+"/motion/OverscrollLayers.kt") for x in ["OVERSCROLL_WEIGHT_TITLE = 0.52f", "OVERSCROLL_WEIGHT_HEADER = 0.42f", "OVERSCROLL_WEIGHT_ACTIONS = 0.66f", "OVERSCROLL_ROW_WEIGHT_BASE = 0.85f", "OVERSCROLL_ROW_WEIGHT_EXTRA = 0.15f", "OVERSCROLL_ROW_DEPTH_LAMBDA = 2.7f"])),
        ("C-21", "NowPlayingUi 读 LocalSheetOverdrag.current", "LocalSheetOverdrag.current" in rd(ui+"/NowPlayingUi.kt")),
        ("C-25", "visualEnvelope 定义/调用点白名单", "fun visualEnvelope(" in rd(ui+"/motion/VisualEnvelope.kt") and "visualEnvelope(" in rd(ui+"/PageStack.kt") and "visualEnvelope(" not in rd(ui+"/PlayerSheet.kt")),
        ("C-33", "四锚点 layoutAnchor 落盘", all(x in rd(ui+"/NowPlayingUi.kt") for x in ['layoutAnchor("player.cover")', 'layoutAnchor("player.title")', 'layoutAnchor("player.seek")', 'layoutAnchor("player.transport")'])),
    ]
    for cid, name, ok in bchecks:
        rows.append({"id": cid, "name": name, "status": "PASS" if ok else "FAIL", "evidence": "grep static ok" if ok else "静态串缺失"})
    passed = sum(1 for x in rows if x["status"] == "PASS")
    return {"passed": passed, "failed": len(rows) - passed, "total": len(rows), "results": rows}

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["static", "unit", "size", "probe", "ci", "selftest"])
    ap.add_argument("--root", default=ROOT)
    ap.add_argument("--out", default="")
    ap.add_argument("--apk", default=""); ap.add_argument("--baseline", default=""); ap.add_argument("--probe-dir", default="")
    a = ap.parse_args(); root = os.path.abspath(a.root)
    if a.cmd == "static":
        res = static(root); print(json.dumps(res, ensure_ascii=False, indent=2)[:2000])
        if a.out: open(a.out, "w", encoding="utf-8").write(json.dumps(res, ensure_ascii=False, indent=2))
        sys.exit(0 if res["failed"] == 0 else 1)
    if a.cmd == "selftest":
        tmp = tempfile.mkdtemp(prefix="silk_r2_selftest_")
        try:
            res = static(tmp)
            ok = res["failed"] >= 16
            print(f"r2 selftest failed={res['failed']}/{res['total']} -> {'PASS' if ok else 'FAIL'}"); sys.exit(0 if ok else 1)
        finally: shutil.rmtree(tmp, ignore_errors=True)
    if a.cmd == "unit":
        out = os.path.join(root, "tools/silk_exam/unit_gate.json")
        r = subprocess.run([sys.executable, os.path.join(root, "tools/silk_exam/unit_gate.py"), "--results", os.path.join(root, "app/build/test-results/testDebugUnitTest"), "--allow", os.path.join(root, "tools/silk_r2_known_failures.txt"), "--json", out], capture_output=True, text=True)
        print(r.stdout); sys.exit(r.returncode)
    if a.cmd == "size":
        if not a.apk or not os.path.exists(a.apk):
            print("FAIL(未实测): 无 APK 产物，无法量体积"); sys.exit(1)
        rel = os.path.getsize(a.apk); base = os.path.getsize(a.baseline) if a.baseline and os.path.exists(a.baseline) else None
        cap = 51_224_858
        ok = rel <= cap and (base is None or rel <= base * 1.002)
        print(json.dumps({"apk": rel, "baseline": base, "cap": cap, "ok": ok})); sys.exit(0 if ok else 1)
    if a.cmd == "probe":
        files = glob.glob(os.path.join(a.probe_dir, "*.json")) if a.probe_dir else []
        if len(files) < 5:
            print("FAIL(未实测): 真机 185Hz 五轮 probe JSON 不足 5 份"); sys.exit(1)
        print(json.dumps({"probe_files": len(files), "ok": True})); sys.exit(0)
    if a.cmd == "ci":
        wf = open(os.path.join(root, ".github/workflows/silk-r2-ci.yml"), encoding="utf-8").read() if os.path.exists(os.path.join(root, ".github/workflows/silk-r2-ci.yml")) else ""
        jobs = ["static-exam", "unit-tests", "build-debug", "baseline-build", "build-release", "size-guard"]
        ok = all(j in wf for j in jobs)
        print(json.dumps({"jobs": [j for j in jobs if j in wf], "missing": [j for j in jobs if j not in wf], "executed_on_github": False, "ok": ok})); sys.exit(0 if ok else 1)

if __name__ == "__main__": main()
