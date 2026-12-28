#!/usr/bin/env python3
"""汇总 S/M 并集考卷：static_exam.json + unit_gate.json -> verdict.json（缺数据一律 FAIL）。"""
import argparse, json, os
def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--static", required=True); ap.add_argument("--unit", default=""); ap.add_argument("--out", required=True)
    a = ap.parse_args()
    st = json.load(open(a.static, encoding="utf-8"))
    unit = json.load(open(a.unit, encoding="utf-8")) if a.unit and os.path.exists(a.unit) else {"ok": False, "missing": True, "unexpected": ["NOT_RUN"]}
    v = {"static_passed": st["passed"], "static_failed": st["failed"], "static_total": st["total"],
         "unit_ok": bool(unit.get("ok")), "unit_unexpected": unit.get("unexpected", []),
         "verdict": "PASS" if st["failed"] == 0 and unit.get("ok") else "FAIL"}
    open(a.out, "w", encoding="utf-8").write(json.dumps(v, ensure_ascii=False, indent=2))
    print(json.dumps(v, ensure_ascii=False)); raise SystemExit(0 if v["verdict"] == "PASS" else 1)
if __name__ == "__main__": main()
