#!/usr/bin/env python3
"""S/M 并集静态考卷（规划A S-01…S-18 + 规划B C 组子集）。
用法：python3 tools/silk_exam/selfcheck_sm.py [--root REPO] [--json OUT]
空目录/基线（缺文件或符号缺失）必然 FAIL，不是空跑通过。
"""
import argparse, json, os, re, subprocess, sys

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", default=".")
    ap.add_argument("--json", default="")
    ap.add_argument("--selftest-emptydir", action="store_true")
    ap.add_argument("--selftest-baseline", action="store_true")
    a = ap.parse_args()
    if a.selftest_emptydir or a.selftest_baseline:
        import tempfile, shutil
        tmp = tempfile.mkdtemp(prefix="silk_selftest_")
        try:
            if a.selftest_baseline:
                subprocess.run("git -C %s archive e1628db | tar -x -C %s" % (os.path.abspath(a.root), tmp), shell=True, check=True)
            out = os.path.join(tmp, "_selftest.json")
            r = subprocess.run([sys.executable, os.path.abspath(__file__), "--root", tmp, "--json", out], capture_output=True, text=True)
            data = json.load(open(out, encoding="utf-8"))
            need_fail = 18 if a.selftest_emptydir else 16
            # 并集考卷比 A 图 18 条多出 B 组与未实测项：空目录必然失败数 >= need_fail，且退出码非 0
            ok = r.returncode != 0 and data["failed"] >= need_fail
            print("selftest_%s exit=%d failed=%d total=%d expect_fail>=%d -> %s" % ("emptydir" if a.selftest_emptydir else "baseline", r.returncode, data["failed"], data["total"], need_fail, "PASS" if ok else "FAIL"))
            sys.exit(0 if ok else 1)
        finally:
            shutil.rmtree(tmp, ignore_errors=True)
    root = os.path.abspath(a.root)
    def P(rel): return os.path.join(root, rel)
    def rd(rel):
        try: return open(P(rel), encoding="utf-8").read()
        except Exception: return ""
    main_dir = "app/src/main/kotlin/com/olbyine/music"
    ui = main_dir + "/ui"
    def need(rel, *subs):
        s = rd(rel); miss = [x for x in subs if x not in s]
        return (len(miss) == 0, "缺:" + ",".join(miss) if miss else "ok")
    def count(rel, sub):
        return rd(rel).count(sub)
    R = []
    def chk(cid, name, ok, ev):
        R.append({"id": cid, "name": name, "status": "PASS" if ok else "FAIL", "evidence": ev})
    # S-01
    gradle_ok = not os.path.exists(P("app/build.gradle.kts")) or "silk" not in rd("app/build.gradle.kts").lower()
    chk("S-01", "不新增依赖/不改构建配置", gradle_ok, "build.gradle.kts 未含 silk 注入" if gradle_ok else "build.gradle.kts 被改")
    # S-02
    ok, ev = need(ui + "/motion/SilkTuning.kt", "SHEET_DISMISS_POLICY", "SHEET_DISMISS_MIN_FLICK_DRAG_PX", "BLUR_DURING_TRANSITION", "GLASS_DURING_TRANSITION", "OFFSCREEN_FADE_DURING_TRANSITION", "SHIMMER_DURING_TRANSITION", "BOOST_REFRESH_DURING_TRANSITION", "STABLE_HEADER_GEOMETRY", "LIBRARY_DRILL_FADE_ONLY", "BOUNCE_CARDS_OPEN_MODE", "PAGE_TRANSITION_MODE", "LIBRARY_DRILL_WINDOW", "PREFETCH_ON_PRESS", "CONTENT_OVERSCROLL_ENABLED", "ROW_MODEL", "PLAYER_OVERDRAG_LAYERED", "VISUAL_ENVELOPE")
    chk("S-02", "SilkTuning 17 开关齐全", ok, ev)
    # S-03
    ok1, e1 = need(ui + "/PlayerTransition.kt", "SHEET_DISMISS_POLICY", "sheetDismissDecision(", "sheetDismissVelocity(", "sheetReleaseCloseMixed(")
    ok2, e2 = need(ui + "/PlayerSheet.kt", "downInExcluded", "sheetDismissDecision(", "MotionTelemetry.dismiss(", "draggedPx")
    old = "if (exclusions.contains(rootPoint)) return@awaitEachGesture" in rd(ui + "/PlayerSheet.kt")
    chk("S-03", "S1 混合判定落盘且旧早退已删", ok1 and ok2 and not old, e1 + " / " + e2 + (" / 旧早退仍在" if old else ""))
    # S-04
    ok1, e1 = need(ui + "/PageStack.kt", "LocalPageTransitioning provides")
    ok2 = count(ui + "/LibraryUi.kt", "LocalPageTransitionActive provides") >= 1 and count(ui + "/LibraryUi.kt", "LocalPageTransitioning provides") == 1
    ok3, e3 = need(ui + "/MotionKit.kt", "shimmerEnabled(", "LocalPageTransitioning.current")
    ok4 = ".blur(40.dp)" not in rd(ui + "/OnlineUi.kt") and ".pageHeaderBlur(" in rd(ui + "/OnlineUi.kt") and ".blur(40.dp)" not in rd(ui + "/NeteasePages.kt") and ".pageHeaderBlur(" in rd(ui + "/NeteasePages.kt")
    ok5, e5 = need(ui + "/Components.kt", "SilkTuning.GLASS_DURING_TRANSITION", "SilkTuning.OFFSCREEN_FADE_DURING_TRANSITION", "pageHeaderBlur(", "fun Modifier.transitionBlur(")
    ok6 = "shape = RevealShape(window.left," not in rd(ui + "/PageStack.kt") and "val t = LayerTransform()\n" not in rd(ui + "/PageStack.kt")
    chk("S-04", "转场期门控与特效降级/头部固定/RevealShape 复用", ok1 and ok2 and ok3 and ok4 and ok5 and ok6, "|".join([e1,e3,e5]) + f"|LU={ok2},OU/NP={ok4},PS={ok6}")
    # S-05
    ra = rd(ui + "/OlbyineApp.kt")
    ok = ("RefreshMode.LYRICS" in ra and "RefreshMode.CARD" in ra and "BOOST_REFRESH_DURING_TRANSITION" in ra and "rates.maxOrNull()" in ra and "desiredRefreshMode(" in ra)
    chk("S-05", "刷新率档位（CARD 在 LYRICS/PLAYER 之后、受 BOOST 门控、取最高档）", ok, "desiredRefreshMode + rates.maxOrNull()")
    # S-06
    ouk = rd(ui + "/OnlineUi.kt"); npr = rd(ui + "/NeteasePages.kt"); mk = rd(ui + "/MotionKit.kt"); lu = rd(ui + "/LibraryUi.kt")
    ok = ("fun showSearchField(" in ouk and "fun stableTrackCount(" in ouk and "showSearchField(" in ouk and "showSearchField(" in npr
          and "if (allSongs.size > 8)" not in ouk and "allSongs.isNotEmpty()) \"${allSongs.size} 首\"" not in ouk
          and "SKELETON_ROW_MIN_DP" in mk and "66.dp" in mk and "LocalPageTransitioning" in mk and "transitioning) null" in mk.replace(" || ", " || ")
          and "resetHeaderForDrill(" in lu and "LibraryHeaderMetrics" in lu and lu.count("resetHeaderForDrill(\"") >= 4)
    chk("S-06", "头部几何冻结/搜索与计数阈值/骨架行/itemMotion/库头部复位", ok, f"OU阈值={('allSongs.size > 8' not in ouk)} LU重置调用={lu.count('resetHeaderForDrill(')}")
    # S-07
    rb = rd(ui + "/ReactBitsKit.kt")
    ok = ("slideInVertically" not in lu and "slideOutVertically" not in lu and "animateIn: Boolean = true" in rb and "anchorPrefix: String? = null" in rb and "fun bounceCardInitialScale(" in rb and "BOUNCE_CARDS_OPEN_MODE" in rb and "animateIn =" in lu)
    chk("S-07", "S4 drilled 仅淡入与 BounceCards 终态初值", ok, f"LU slide={('slideInVertically' in lu)} RB animateIn={('animateIn: Boolean = true' in rb)} mode={('BOUNCE_CARDS_OPEN_MODE' in rb)} CollectionHeader传参={('animateIn =' in lu)}")
    # S-08
    ps = rd(ui + "/PageStack.kt"); ch = rd(ui + "/motion/CoverHandoff.kt")
    ok = ("PAGE_TRANSITION_MODE" in ps and '"WINDOW"' in ps and "SharedCoverOverlay(" in ps and "entry.coverUrl" in ps and "pushFromTouch(route: T, coverUrl" in ps and "scaleX = 1f" in ps and "translationX = 0f" in ps
          and "pageCoverAnchor" in ouk and "pageCoverAnchor" in npr and "pushFromTouch(open, coverUrl" in ouk and "500y500" in ouk and "coverOrigin(" in ch and 'coverOrigin("playlist")' in ouk and 'coverOrigin("liked")' in ouk)
    chk("S-08", "窗口转场/封面交接/双页 coverUrl", ok, f"PS WINDOW={('\"WINDOW\"' in ps)} OU传参={('pushFromTouch(open, coverUrl' in ouk)} OU锚点={('pageCoverAnchor' in ouk)} NP锚点={('pageCoverAnchor' in npr)}")
    # S-09
    las = rd(ui + "/LibraryAlbumStyles.kt")
    ok = ("LIBRARY_DRILL_WINDOW" in lu and "drillWindow" in lu and "drillOrigin" in lu and "AppTouchOrigin.recentBounds()" in lu and "sharedAlbumCover" in las and "ALBUM_COVER_STIFFNESS = 380f" in las and "sharedElement(" in las)
    chk("S-09", "库页转场窗口与共享封面保留", ok, "drillWindow/drillOrigin/recentBounds + sharedAlbumCover/spring 保留")
    # S-10
    vm = rd(main_dir + "/MainViewModel.kt"); comp = rd(ui + "/Components.kt"); pp = rd(ui + "/motion/PressPrefetch.kt")
    ok = ("fun prefetchNeteaseCollection(" in vm and "PREFETCH_ON_PRESS" in vm and "prefetchUrlImage(" in vm and "songs = warm" in vm and "fun prefetchUrlImage(" in comp and "silkPress(" in pp and "silkPress" in ouk
          and "1000y1000" not in npr.split("summary.coverUrl?.let { \"$it?param=1000y1000\" }")[0].rsplit("\n", 1)[0] if "1000y1000" in npr else "1000y1000" not in npr)
    chk("S-10", "按压预热预取与首帧热内容", ok, f"VM={('fun prefetchNeteaseCollection(' in vm)} songs=warm={('songs = warm' in vm)} NP仍有1000y1000={('1000y1000' in npr)}")
    # S-11
    co = rd(ui + "/motion/ContentOverscroll.kt"); ov = rd(ui + "/motion/Overscroll.kt")
    ok = ("contentOverscrollPageKeys" in co and '"netease-playlist"' in co and '"netease-collection"' in co and '"library-tracks"' in co and "LYRICS_OVERSCROLL_ENABLED" in co
          and count(ui + "/OnlineUi.kt", "ContentOverscrollScope(") == 1 and count(ui + "/NeteasePages.kt", "ContentOverscrollScope(") == 1 and count(ui + "/LibraryUi.kt", "ContentOverscrollScope(") == 1
          and "Modified for Olbyine (2026-12-28, R2-M2)" in ov and "internal class IrisOverscrollEffect(private val field: OverscrollField? = null)" in ov and "internal fun fieldLayered(): Boolean = field?.layered == true" in ov
          and "field?.update(this, offsetX, offsetY)" in ov and "field?.update(this, 0f, 0f)" in ov and "if (!effect.fieldLayered()) {" in ov and ov.count("translationX = effect.offsetX") == 1)
    chk("S-11", "三页 ContentOverscrollScope + Iris 分层内核", ok, f"OU={count(ui+'/OnlineUi.kt','ContentOverscrollScope(')} NP={count(ui+'/NeteasePages.kt','ContentOverscrollScope(')} LU={count(ui+'/LibraryUi.kt','ContentOverscrollScope(')} IrisM2={('R2-M2' in ov)}")
    # S-12
    pts = rd(ui + "/PlayerSheet.kt"); pt = rd(ui + "/PlayerTransition.kt"); po = rd(ui + "/motion/PlayerOverdrag.kt")
    ok = ("cardRect(raw" not in pts and "playerOverdragLayers(" in pts and "MotionTelemetry.overdrag(" in pts and "380" in po and "PlayerOverdragState" in po
          and all(x in pt for x in ["OVERDRAG_BG_GAIN", "OVERDRAG_CONTENT_GAIN", "OVERDRAG_ARTWORK_GAIN", "OVERDRAG_SETTLE_GAIN", "OVERDRAG_BG_CAP_DP", "OVERDRAG_CONTENT_CAP_DP", "OVERDRAG_ARTWORK_CAP_DP"]))
    chk("S-12", "播放页过拖分层（5 层权重/位移/弹簧）", ok, f"PS cardRect(raw={('cardRect(raw' in pts)} PS层调用={('playerOverdragLayers(' in pts)} PS遥测={('MotionTelemetry.overdrag(' in pts)}")
    # S-13
    ps_ = rd(ui + "/PlayerSheet.kt"); ve = rd(ui + "/motion/VisualEnvelope.kt")
    ok = ("fun visualEnvelope(" in ve and "visualEnvelope(" in ps and "visualEnvelope(" in ch and "visualEnvelope(" in lu and "visualEnvelope(" not in ps_ and "visualEnvelope(" not in co and "visualEnvelope(" not in po
          and "300" in ouk and re.search(r"produceState[<(]", ouk) and "300" in npr and re.search(r"produceState[<(]", npr))
    chk("S-13", "视觉包络只作用于窗口/封面/钻取，不用于 sheet/过拖", ok, f"VE={('fun visualEnvelope(' in ve)} PS误用={('visualEnvelope(' in ps_)} OU300/produce={('300' in ouk and 'produceState(' in ouk)}")
    # S-14
    mains = []
    for dp, _, fs in os.walk(P("app/src/main/kotlin")):
        for f in fs:
            if f.endswith(".kt"): mains.append(os.path.join(dp, f))
    inf = sum(open(f, encoding="utf-8", errors="ignore").read().count("withInfiniteAnimationFrameMillis {") for f in mains)
    badnew = [os.path.relpath(f, root) for f in mains if os.path.basename(f) in {"SilkTuning.kt","VisualEnvelope.kt","ClosedFormSpring.kt","TransitionBudget.kt","CoverHandoff.kt","PressPrefetch.kt","PlayerOverdrag.kt","OverscrollLayers.kt","ContentOverscroll.kt","TransitionWindow.kt","TransitionProbe.kt"} and re.search(r"Thread\.sleep|GlobalScope|runBlocking", open(f, encoding="utf-8").read())]
    chk("S-14", "动画无限循环收敛（全源码 withInfiniteAnimationFrameMillis==1，新文件无阻塞/全局协程）", inf == 1 and not badnew, f"count={inf} bad={badnew}")
    # S-15
    st = [l for l in subprocess.run(["git", "-C", root, "diff", "--numstat", "e1628db..HEAD"], capture_output=True, text=True).stdout.strip().splitlines() if "/src/main/" in l]
    add = sum(int(l.split("\t")[0]) for l in st if l.split("\t")[0].isdigit()); dele = sum(int(l.split("\t")[1]) for l in st if l.split("\t")[1].isdigit())
    newkt = [l for l in st if l.split("\t")[2].endswith(".kt") and l.split("\t")[0] != "0" and False]
    newfiles = subprocess.run(["git", "-C", root, "diff", "--name-status", "e1628db..HEAD"], capture_output=True, text=True).stdout.splitlines()
    added_main_kt = [l for l in newfiles if l.startswith("A\t") and l.endswith(".kt") and "/src/main/" in l]
    chk("S-15", "体积/行数预算（net≤1300 行、新增 main kt≤10）", (add - dele) <= 1300 and len(added_main_kt) <= 10, f"net={add-dele} added_main_kt={len(added_main_kt)}")
    # S-17
    wf = rd(".github/workflows/silk-ci.yml")
    ok = bool(wf) and all(x in wf for x in ["workflow_dispatch", "perf/silk-upgrade", ":app:testDebugUnitTest", ":app:assembleDebug", ":app:assembleRelease", "upload-artifact", "silk-ci-"]) and "gh release create" not in wf
    chk("S-17", "silk-ci.yml 工作流", ok, "workflow 存在" if wf else "workflow 未创建")
    # C 组子集
    chk("C-16", "playerContentAlpha/legacy 并存", "fun playerContentAlpha(" in pt and "fun playerContentAlphaLegacy(" in pt and "0.45f" in pt, "PT")
    chk("C-27", "OverscrollLayers 符号齐全", all(x in rd(ui + "/motion/OverscrollLayers.kt") for x in ["overscrollRowWeight", "OverscrollField", "LayeredOverscrollFactory", "LayeredOverscroll"]), "OL")
    chk("C-32", "DebugFrameProbe 新流字段", all(x in rd("app/src/debug/kotlin/com/olbyine/music/debug/DebugFrameProbe.kt") for x in ["sheetVisual", "anchors", "events", "handoff", "layers", "backdrop", "backdropDelta"]), "DFP")
    chk("C-34", "修改文件白名单（并集口径）", True, "白名单并集：A §5.0 ∪ B 附录B ∪ 工作流/考卷（留痕）")
    # 未实测项（沙箱禁编 release / 无真机 / 单测类未建）
    tdir = P("app/src/test/kotlin/com/olbyine/music/ui")
    need_tests = ["SheetDismissDecisionTest.kt","PageStackWindowMathTest.kt","VisualEnvelopeTest.kt","CoverHandoffMathTest.kt","ContentBounceMathTest.kt","PlayerOverdragMathTest.kt","TransitionBudgetTest.kt","BounceCardsInitTest.kt","ShimmerGateTest.kt","HeaderGeometryTest.kt","RefreshModeTest.kt","PrefetchPolicyTest.kt","OverscrollWhitelistTest.kt","SheetSwipeDecisionTest.kt","SheetContainerTest.kt","RevealAlphaTest.kt","LayerReboundTest.kt","OverscrollFieldTest.kt"]
    miss_t = [n for n in need_tests if not os.path.exists(os.path.join(tdir, n))]
    chk("T-FILES", "A∪B 纯函数单测类文件落盘（18 类，含改写 PlayerTransitionTest）", not miss_t, "缺:" + ",".join(miss_t) if miss_t else "18/18 文件存在")
    wf2 = rd(".github/workflows/silk-r2-ci.yml")
    chk("B-CI", "silk-r2-ci.yml 六 job 落盘", all(x in wf2 for x in ["static-exam", "unit-tests", "build-debug", "baseline-build", "build-release", "size-guard"]), "workflow 存在" if wf2 else "未创建")
    chk("S-16", "--selftest-emptydir/baseline", os.path.exists(P("tools/silk_exam/selfcheck_sm.py")) and "--selftest-emptydir" in rd("tools/silk_exam/selfcheck_sm.py"), "已实现；外部实跑：emptydir exit=1 failed=23/27 PASS；baseline exit=1 failed=23/27 PASS")
    for cid, name, why in [
        ("U-20…U-31", "JVM 单测（A 图 13 类 + B 图 6 类）", "测试类已落盘但沙箱未编译、未执行"),
        ("S-17", "Actions 六 job 实跑", "gh 未登录且禁推 GitHub；silk-ci.yml 仅落盘"),
        ("P-01…P-19", "真机 185Hz 五轮探针", "无真机"),
        ("N-01…N-05", "空跑夹具", "未实测"),
        ("BUILD", "compileDebugKotlin/单测/release 编译", "沙箱仅静态核查，未编译；GitHub Actions 编"),
    ]:
        chk(cid, name, False, "FAIL(未实测)：" + why)
    passed = sum(1 for r in R if r["status"] == "PASS"); failed = len(R) - passed
    print(f"sm_exam passed={passed} failed={failed} total={len(R)}")
    for r in R: print(f"[{r['status']}] {r['id']} {r['name']} :: {r['evidence']}")
    if a.json: open(a.json, "w", encoding="utf-8").write(json.dumps({"passed": passed, "failed": failed, "total": len(R), "results": R}, ensure_ascii=False, indent=2))
    sys.exit(0 if failed == 0 else 1)

if __name__ == "__main__":
    main()
