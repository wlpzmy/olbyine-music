#!/usr/bin/env python3
"""JVM 单测门闸：解析 app/build/test-results/testDebugUnitTest/*.xml，基线白名单外失败一律非 0。
用法：python3 tools/silk_exam/unit_gate.py [--results DIR] [--allow FILE] [--json OUT]
"""
import argparse, glob, json, os, sys, xml.etree.ElementTree as ET

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--results", default="app/build/test-results/testDebugUnitTest")
    ap.add_argument("--allow", default=os.path.join(os.path.dirname(__file__), "known_baseline_failures.txt"))
    ap.add_argument("--json", default="")
    a = ap.parse_args()
    allow = set()
    if os.path.exists(a.allow):
        for l in open(a.allow, encoding="utf-8"):
            l = l.strip()
            if l and not l.startswith("#"): allow.add(l)
    files = sorted(glob.glob(os.path.join(a.results, "*.xml")))
    out = {"suites": 0, "tests": 0, "failures": [], "allowed": [], "unexpected": [], "missing": not files}
    for f in files:
        root = ET.parse(f).getroot()
        out["suites"] += 1
        for tc in root.iter("testcase"):
            out["tests"] += 1
            name = "%s.%s" % (tc.get("classname", "").split(".")[-1], tc.get("name", ""))
            fail = tc.find("failure") is not None or tc.find("error") is not None
            if not fail: continue
            hit = any(name == x or name.startswith(x + ".") or name.startswith(x) for x in allow)
            (out["allowed"] if hit else out["unexpected"]).append(name)
    out["ok"] = bool(files) and not out["unexpected"]
    print(json.dumps(out, ensure_ascii=False, indent=2))
    if a.json: open(a.json, "w", encoding="utf-8").write(json.dumps(out, ensure_ascii=False, indent=2))
    sys.exit(0 if out["ok"] else 1)

if __name__ == "__main__":
    main()
