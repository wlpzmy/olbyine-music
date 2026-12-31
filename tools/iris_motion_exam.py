#!/usr/bin/env python3
"""Iris R3 大版本动效考卷：static 静态检查 + unit JUnit XML 汇总 + judge 合并判定。"""
import argparse, json, os, re, sys, glob, xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "app/src/main/kotlin/com/olbyine/music")
MOTION = os.path.join(SRC, "ui/motion")

def read(path):
    try:
        with open(path, encoding="utf-8") as f: return f.read()
    except OSError: return ""

def corpus():
    out = {}
    for base, _, files in os.walk(SRC):
        for fn in files:
            if fn.endswith(".kt"): out[fn] = read(os.path.join(base, fn))
    return out

def static_checks():
    c = corpus(); all_text = "\n".join(c.values())
    checks = []
    def add(cid, ok, detail): checks.append({"id": cid, "status": "PASS" if ok else "FAIL", "detail": detail})
    add("A-01", all(os.path.exists(os.path.join(MOTION, f)) is False for f in ["OverscrollLayers.kt","ContentOverscroll.kt","VisualEnvelope.kt"]) and "LayeredOverscroll" not in all_text and "ContentOverscroll" not in all_text,
        "分层/包络文件已删除且无 LayeredOverscroll/ContentOverscroll 引用")
    toks = c.get("IrisMotionTokens.kt", "")
    need = ["PAGE_PUSH_RESPONSE","PAGE_POP_RESPONSE","PAGE_GESTURE_RESPONSE","PAGE_PARALLAX","SCRIM_ALPHA","SHEET_OPEN_STIFFNESS","SHEET_CLOSE_STIFFNESS","SHEET_RETURN_STIFFNESS","SHEET_RETURN_DAMPING","SHEET_OVERDRAG_LIMIT_DP","SHEET_OVERDRAG_COEFF","TOUCH_GLOW_STRENGTH","TOUCH_GLOW_RADIUS_DP"]
    miss = [n for n in need if n not in toks]
    add("A-02", not miss, "IrisMotionTokens 缺: " + (",".join(miss) if miss else "无"))
    fling_calls = len(re.findall(r"flingBehavior\s*=\s*rememberIrisFlingBehavior\(\)", all_text))
    add("A-03", fling_calls >= 6 and "Apache License" in c.get("Fling.kt", ""), f"主列表 flingBehavior 接入 {fling_calls} 处（需≥6），Fling.kt Apache 头")
    add("A-04", "visualEnvelope" not in all_text and "VISUAL_ENVELOPE" not in all_text, "visualEnvelope/VISUAL_ENVELOPE 无残留")
    add("A-05", ("fun playerArtworkOnPage(" in c.get("PlayerTransition.kt", "") or "SHEET_HANDOFF_START" in c.get("PlayerTransition.kt", "")) and "playerPanelRect" in c.get("PlayerTransition.kt", ""), "PlayerTransition 四边面板/单封面承接已实现")
    add("A-06", c.get("PlayerOverdrag.kt", "").count("fun playerOverdragLayers(") == 1, "playerOverdragLayers 唯一定义")
    add("A-07", "miniOnly" not in c.get("PlayerSheet.kt", ""), "PlayerSheet 无 miniOnly 分支")
    add("A-08", "PlaylistHeroHost" in c.get("PageStack.kt", "") and "pushFromHero" in c.get("PageStack.kt", "") and "SharedCoverOverlay(" not in c.get("PageStack.kt", "") and "SharedCoverOverlay(" not in c.get("OnlineUi.kt", ""), "Hero host 接入 PageStack，主页面无 SharedCoverOverlay 调用")
    add("A-09", "RevealShape" not in c.get("PageStack.kt", "") and 'PAGE_TRANSITION_MODE == "WINDOW"' not in all_text and "pageRevealAlpha" not in all_text, "PageStack 无 RevealShape/WINDOW/pageRevealAlpha")
    expose_hits = sum(1 for fn in ["OnlineUi.kt","NeteasePages.kt","ExposeColor.kt"] if "exposeColor" in c.get(fn, ""))
    add("A-10", expose_hits >= 3, f"exposeColor 命中文件 {expose_hits}/3（OnlineUi/NeteasePages/ExposeColor）")
    add("A-11", "TouchMotion.kt" in c and "touchMotion" in c.get("Components.kt", "") and "persistentGlow" not in all_text and "softShadow" not in all_text,
        "TouchMotion 移植 + pressable 接入；无 persistentGlow/softShadow")
    add("A-12", "fun edge(" in c.get("Haptics.kt", "") and "onEdgeTick" in c.get("Overscroll.kt", ""), "Haptics.edge 与 Overscroll onEdgeTick 接线")
    add("A-13", "PlaylistHeroSpec" in c.get("PlaylistHeroMath.kt", "") and "PlaylistHeroHost" in c.get("PlaylistHeroHost.kt", ""), "Hero 数学/宿主文件存在")
    host = c.get("PlaylistHeroHost.kt", ""); online = c.get("OnlineUi.kt", ""); over = c.get("Overscroll.kt", "")
    add("F-01", "heroChromeAlpha(p)" in host and "alpha = heroPageAlpha(p)" in host and "LocalHeroProgress" in host
        and ("anchors?.header" in host or "anchors?.heroHeader" in host) and "heroCoverReveal" in host and "heroRowReveal" in host,
        "R3-FIX4/R3-FIX14：Hero 取消外层整页框/裁剪/缩放，网易云与洛雪共用整页 heroPageAlpha 浮现；封面用真实 header 锚点；逐元素显现 modifier 存在")
    add("F-02", "heroChromeReveal" in online and "heroCoverReveal" in online and "heroRowReveal" in online
        and 'pageCoverAnchor("header")' in online,
        "R3-FIX：详情页接入 chrome/row/cover 分层显现与 112dp 封面锚点")
    add("F-03", "overscrollClip" in online and "clipToBounds()" in online and "headerCover" in online
        and "pageSurface().clickable" in online,
        "R3-FIX：顶部钉住模糊头图底 + 底部视口裁剪区（防露灰条与元素重叠）")
    add("F-04", "Stiffness = 140f" in over and "Damping = 23.664f" in over and "critical" in over
        and "{ entry.progress.value }" in c.get("PageStack.kt", ""),
        "R3-FIX：Overscroll 临界阻尼柔和回弹；PageStack 以 lambda 传 progress 不整页重组")
    bd = c.get("Backdrop.kt", "")
    bypass_ok = re.search(r"dynamics\?\.bypass\?\.invoke\(\) == true\) \{[^}]*drawContent\(\)[^}]*return@drawWithContent", bd, re.S) is not None
    add("F-05", bypass_ok, "R3-FIX2：glass bypass 分支补 drawContent，转场窗口不再吞掉整页内容（白屏根因）")
    pt = c.get("PlayerTransition.kt", ""); ps = c.get("PlayerSheet.kt", "")
    add("F-06", "fun playerContentOffsetY(" in pt and "translationY = playerContentOffsetY(sheet.value, currentBounds().top)" in ps
        and "PLAYER_ARTWORK_HANDOFF_START = 0.985f" in toks,
        "R3-FIX2：播放页内容随卡片顶边平移 + 封面交接收窄到末段，消除双标题/控件残片")
    kuwo = c.get("KuwoUi.kt", "")
    add("F-07", "PlaylistOriginCache.record(\"lx:" in kuwo and "PlaylistOriginCache.record(\"kw:PLAYLIST:" in kuwo
        and "PlaylistOriginCache.record(\"kw:BOARD:" in kuwo and "pages.pushFromHero(" in kuwo
        and "heroCoverReveal().pageCoverAnchor(\"header\")" in kuwo and "heroChromeReveal()" in kuwo and "heroRowReveal(index)" in kuwo,
        "R3-FIX2：洛雪卡片记录起点并接入 Hero/元素揭示，修复无卡片动效")
    phm = c.get("PlaylistHeroMath.kt", ""); ch = c.get("CoverHandoff.kt", ""); vm = c.get("MainViewModel.kt", ""); nx = c.get("NeteaseExplore.kt", "")
    add("F-08", "panelShapeBg" not in host and "panelShapeContent" not in host and "heroPanelRect" not in host
        and "scaleX = s" not in host and "heroScaledCoverRect" not in host and "clip = false" not in host
        and "fun heroPageAlpha(" in phm and "fun heroPageBackdropAlpha(" in phm
        and "HERO_PAGE_ALPHA_SPAN = 0.55f" in toks and "HERO_PAGE_BACKDROP_ALPHA_SPAN = 0.08f" in toks
        and "alpha = heroPageAlpha(p)" in host and "heroBackdrop = Modifier.fillMaxSize().heroPageBackdropSurface()" in host
        and "alpha = heroPageBackdropAlpha(p)" in host and "lerpRect(coverOrigin, targetLocal, travel)" in host
        and "anchors?.heroHeader" in host and "recordHeroLocal" in ch,
        "R3-FIX16：取消外层整页框/裁剪/缩放；页底玻璃背景拆成独立层按 heroPageBackdropAlpha(.08) 快速铺满，内容按 heroPageAlpha(.55) 慢淡入；背景先不透明杜绝重影，飞行封面直达页头锚点")
    add("F-09", "NETEASE_SKELETON_DELAY_MS = 0L" in online and "delay(NETEASE_SKELETON_DELAY_MS)" in online
        and "animateFloatAsState" in online and "skeletonRows(10, compact = true)" not in online
        and "?param=200y200" not in online and "headerCover?.let { \"$it?param=500y500\" }" in online
        and "skeletonRows(10, compact = true)" not in online
        and "PlaylistOriginCache.record(playlist.id.toString(), cardRect, coverRect, playlist.coverUrl)" in online
        and "PlaylistOriginCache.record(playlist.id.toString(), cardRect, coverRect, playlist.coverUrl)" in nx
        and "prefetchUrlImage(heroUrl, 256)" in online and "prefetchUrlImage(heroUrl, 256)" in nx
        and "prefetchUrlImage(url, 256)" in vm,
        "R3-FIX15：网络歌单展开首帧即骨架（延迟 0），不再先空白 420ms 再整块 pop-in；封面统一 500y500/256 缓存键并记录/预取网易云卡片起点")
    add("F-10", "fun playerMiniChromeAlpha(" in pt and "alpha = playerMiniChromeAlpha(pv)" not in ps
        and "alpha = playerMiniChromeAlpha(p)" in ps
        and "alpha = playerBackdropAlpha(sheet.value)" in ps
        and "alpha = playerMiniSurfaceAlpha(sheet.value.coerceIn(0f, 1f))" in ps
        and "SHEET_MINI_FADE_START = 0.02f" in toks and "SHEET_MINI_FADE_SPAN = 0.14f" in toks
        and "SHEET_BG_ALPHA_GATE = 0.06f" in toks,
        "R3-FIX6+R3-FIX11：只淡出 miniRow 文字/控件；底色不再走 .06 门槛，迷你玻璃表面按卡片矩形连续铺满并随底色渐显（消除白边白闪与终末单帧换面）")
    comp = c.get("Components.kt", ""); silk = c.get("SilkTuning.kt", "")
    add("F-11", "transformOrigin = TransformOrigin(0f, 0f)" in host and "import androidx.compose.ui.graphics.TransformOrigin" in host
        and "translationX = rect.left" in host and "translationY = rect.top" in host,
        "R3-FIX5：飞行封面缩放改为左上角轴心（translation=rect.left/top），消除默认中心缩放导致的 +35px 漂移、入位停顿与交接跳变")
    add("F-12", "pageHeaderBlur" not in online and "const val OFFSCREEN_FADE_DURING_TRANSITION = true" in silk
        and "CompositingStrategy.Offscreen" in comp and "DstIn" in comp
        and "SilkTuning.OFFSCREEN_FADE_DURING_TRANSITION" in comp,
        "R3-FIX5：歌单页头背景去掉落定后才补的模糊（不再先半透再模糊），羽化在转场全程用离屏 DstIn 生效、背景图底边柔和收边")
    pgs = c.get("PageStack.kt", ""); af = c.get("ArtworkFeather.kt", ""); np = c.get("NowPlayingUi.kt", "")
    add("F-13", "fun playerArtworkRect(" in pt and "lerpRect(mini, full, progress.coerceIn(0f, 1f))" in pt
        and "playerPanelRect(p, mini, full.width, full.height)" in ps
        and "PAGE_HERO_PUSH_RESPONSE = .46f" in pgs and "PAGE_HERO_POP_RESPONSE = .44f" in pgs
        and "if (entry.heroSpec != null) pageHeroPushSpec() else pagePushSpec()" in pgs
        and "if (entry.heroSpec != null) pageHeroPopSpec() else pagePopSpec()" in pgs,
        "R3-FIX6：飞行封面与卡片同 p 同四边线性插值（消 p²/p³ 滞后与独立割裂）；Hero 歌单卡片弹簧放慢到 .46/.44 且只作用于 heroSpec")
    add("F-14", "fullCoverFeatherStops(" in af and "fullCoverFeatherStops(featherTop, featherBottomStart)" in np
        and "fullCoverFeatherStops(shared.featherTop, shared.featherBottomStart)" in ps
        and "BlendMode.DstIn" in ps and "CompositingStrategy.Offscreen" in ps
        and "var featherTop by mutableFloatStateOf(0f)" in ps and "shared.featherTop = featherTop" in np
        and "shared.featherBottomStart = featherBottomStart" in np,
        "R3-FIX6：全屏封面羽化曲线由页面与飞行封面共用，飞行封面首帧即套 DstIn 离屏羽化，不再先硬边棱角再抽一下")
    add("F-15", "fun playerBackdropAlpha(" in pt and "fun playerMiniSurfaceAlpha(" in pt
        and "PLAYER_GLASS_HANDOFF_SPAN = .08f" in pt
        and "smoothstep(progress.coerceIn(0f, 1f) / PLAYER_GLASS_HANDOFF_SPAN)" in pt
        and "fun playerMiniSurfaceRect(" in pt
        and "val rect = playerMiniSurfaceRect(pv, currentBounds(), host.width, host.height)" in ps
        and "Constraints.fixed(w, h)" in ps and "placeable.place(rect.left.roundToInt(), rect.top.roundToInt())" in ps
        and "alpha = playerBackdropAlpha(sheet.value)" in ps
        and "alpha = playerMiniSurfaceAlpha(sheet.value.coerceIn(0f, 1f))" in ps
        and "alpha = (sheet.value / SHEET_BG_ALPHA_GATE)" not in ps,
        "R3-FIX11/R3-FIX16：收起终末底色按 smoothstep 连续淡出、迷你玻璃表面矩形随卡片同进度变化（p=0 精确等于定格迷你条），交接窗口收紧到 .08 不再出现大尺寸半透明玻璃块")
    add("F-16", "fun playerArtworkOnPage(" in pt and "PLAYER_ARTWORK_SETTLE_P = 1f" in pt
        and "fun playerFlightArtworkAlpha(" in pt and "fun playerPageArtworkAlpha(" in pt
        and "var artworkOnPage: () -> Boolean = { true }" in ps
        and "shared.artworkOnPage = { playerArtworkOnPage(sheet.value, sheet.dragging) }" in ps
        and "alpha = (playerFlightArtworkAlpha(raw, sheet.dragging) * (1f - abs(pager.value) * 2f)).coerceIn(0f, 1f)" in ps
        and "if (!shared.artworkOnPage()) return@drawWithContent" in np
        and "if (shared.artworkOnPage()) drawContent()" not in np
        and "alpha = if (shared.artworkOnPage()) 1f else 0f" in np
        and "shared.artworkHandoff()" not in np and "playerArtworkHandoff(" not in ps,
        "R3-FIX7/R3-FIX16：清晰封面单实例硬交接：转场/拖拽只绘制飞行封面，页面清晰封面整块不绘制；页面 80dp 模糊氛围底恢复全程绘制，不再在落定帧突现/消失")
    add("F-17", "fun stablePlayerTopInsetPx(" in pt and "fun stablePlayerBottomInsetPx(" in pt
        and "WindowInsets.statusBarsIgnoringVisibility.getTop(safeDensity)" in np
        and "WindowInsets.displayCutout.getTop(safeDensity)" in np
        and "WindowInsets.navigationBarsIgnoringVisibility.getBottom(safeDensity)" in np
        and "stablePlayerTopInsetPx(" in np and "stablePlayerBottomInsetPx(" in np
        and "Modifier.fillMaxWidth().padding(top = stableTop)" in np
        and "Modifier.fillMaxSize().padding(bottom = stableBottom).padding(horizontal = 26.dp)" in np
        and "val navBottom = stableBottom" in np and "val statusTop = stableTop" in np
        and "Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 26.dp)" not in np
        and "Modifier.fillMaxWidth().statusBarsPadding()) {\n                PlayerTopBar(" not in np
        and "openSettledAt" not in ps and "artworkMicroBounceScale(" not in ps,
        "R3-FIX8：全屏播放页布局安全区只用忽略显隐的稳定 insets（状态栏/挖孔最大 + 导航栏），不跟随系统栏隐藏动画与延迟补回挖孔而末帧跳位；飞行封面不在 p=1 交接前做微回弹缩放")
    # R3-FIX9：洛雪/歌单 Hero 展开首帧有内容不白屏；播放展开封面压暗随同一进度渐变不突变。
    comp = c.get("Components.kt", ""); phm = c.get("PlaylistHeroMath.kt", ""); toks = c.get("IrisMotionTokens.kt", "")
    add("F-18", "fun heroPageAlpha(p: Float): Float" in phm
        and "return smoothstep(q / HERO_PAGE_ALPHA_SPAN)" in phm
        and "fun heroPageSurfaceBypass(" in phm
        and "heroPageSurfaceBypass(transition.value, inHeroHost)" in comp
        and "val inHeroHost = LocalHeroProgress.current != null" in comp
        and "fun playerArtworkDimAlpha(" in pt and "FULL_COVER_PAUSE_DIM = .18f" in pt
        and "var restingDim by mutableFloatStateOf(0f)" in ps
        and "playerArtworkDimAlpha(shared.progress(), shared.restingDim)" in ps
        and "shared.restingDim = dim" in np and "fullCoverRestingDim(playing)" in np
        and "if (coverDim > 0f) drawRect(Color.Black.copy(alpha = coverDim))" in ps
        and "opaqueFirstFrame" not in phm and "integratedCover" not in phm
        and "if (inHeroHost) return this" in comp and "heroPageBackdropSurface" in comp
        and "fun heroPageBackdropAlpha(p: Float): Float" in phm,
        "R3-FIX9/R3-FIX10/R3-FIX14/R3-FIX16：Hero 页底保持真实玻璃底（不回退白屏修复）；背景层 heroPageBackdropAlpha(.08) 与内容层 heroPageAlpha(.55) 分离；删除按宿主分叉的 opaqueFirstFrame/integratedCover；播放封面压暗仍按同一进度 p 渐变无突暗")
    # R3-FIX10：飞行封面保持在页内容之上，但全屏播放页顶栏下载胶囊在转场期由飞行封面之后的上层槽位按同一
    # 播放页本地占位与同一平移/alpha 链复绘；页面内原胶囊转场期 alpha=0 占位，落定 p=1 原位接管。
    art_at = ps.find("if (artwork != null && full != null")
    pages_at = ps.find("Box(pagesLayer)")
    pill_call_at = ps.find("content = topPillOverlay,")
    app = c.get("OlbyineApp.kt", ""); np = c.get("NowPlayingUi.kt", "")
    add("F-19", art_at != -1 and pages_at != -1 and pill_call_at != -1 and pages_at < art_at < pill_call_at
        and "PlayerTopPillOverlay(" in ps and "shared.topPillLocalRect" in ps
        and "val dy = playerContentOffsetY(raw, miniTop()) - ov.contentPx" in ps
        and "alpha = playerContentAlpha(shared.progress())" in ps
        and "shared.topPillLocalRect = page.localBoundingBoxOf(coords, clipBounds = false)" in np
        and "alpha = if (shared.artworkOnPage()) 1f else 0f" in np
        and "shared.fullCoverTopPill = true" in np
        and "topPillOverlay = if (track != null)" in app
        and "DownloadInlinePill(LocalTrackDownloadState(track)" in app,
        "R3-FIX10：播放页飞行封面层之后的顶层槽位按页面内胶囊本地占位、同一平移链与同一 alpha 曲线复绘顶栏下载胶囊；页面内原胶囊转场期 alpha=0 占位、落定 p=1 原位接管，不再被封面羽化切半/叠影")
    # R3-FIX11：飞行封面补齐页面同源底部渐进模糊层与贴顶暗角；收起终末底色/液态玻璃连续交接且终末=定格。
    add("F-20", "fun fullCoverBlurStops(" in af and "FULL_COVER_BLUR = 28.dp" in np
        and "FULL_COVER_BLUR_CURVE" in af and "FULL_COVER_TOP_SCRIM_ALPHA = .22f" in af
        and "fullCoverBlurStops(featherBottomStart)" in np and "FULL_COVER_TOP_SCRIM_ALPHA" in np
        and "var fullCoverTopScrim by mutableFloatStateOf(0f)" in ps
        and "shared.fullCoverTopScrim = topScrim" in np and "shared.fullCoverTopScrim = 0f" in np
        and "val topScrim = shared.fullCoverTopScrim" in ps
        and "Brush.verticalGradient(*fullCoverBlurStops(shared.featherBottomStart))" in ps
        and ".blur(FULL_COVER_BLUR, BlurredEdgeTreatment.Rectangle)" in ps
        and "PLAYER_GLASS_HANDOFF_SPAN = .08f" in pt
        and "fun playerBackdropAlpha(" in pt and "fun playerMiniSurfaceAlpha(" in pt
        and "fun playerMiniSurfaceRect(" in pt and "playerMiniSurfaceRect(pv, currentBounds(), host.width, host.height)" in ps
        and "alpha = playerBackdropAlpha(sheet.value)" in ps
        and "alpha = playerMiniSurfaceAlpha(sheet.value.coerceIn(0f, 1f))" in ps,
        "R3-FIX11：展开飞行封面与页面共用底部渐进模糊带/顶栏暗角，p=1 换手无质地亮度跳变；收起终末底色与随卡片矩形变化的液态玻璃表面连续交接，p=0 与定格完全一致")
    # R3-FIX12：洛雪页头真实封面是唯一实例，取消独立飞行 overlay；展开不再跨标题区、收起整页+封面连续淡出无残影。
    stack = c.get("PageStack.kt", "")
    add("F-21", "fun sharedPlaylistHeroSpec(" in phm
        and "sharedPlaylistHeroSpec(" in online and "sharedPlaylistHeroSpec(" in kuwo
        and " PlaylistHeroSpec(" not in kuwo and " PlaylistHeroSpec(" not in online
        and "opaqueFirstFrame" not in kuwo and "integratedCover" not in kuwo
        and "opaqueFirstFrame" not in online and "integratedCover" not in online
        and "LocalHeroOpaqueFirstFrame" not in host and "LocalHeroIntegratedCover" not in host
        and 'if (spec.coverUrl != null && coverOrigin.width > 0f)' in host
        and "alpha = heroPageAlpha(p)" in host
        and "alpha = heroFlyingCoverAlpha(p)" in host
        and "alpha = heroHeaderCoverAlpha(p)" in host
        and "heroChromeAlpha(p)" in host
        and "alpha = heroRowAlpha(p, index)" in host
        and "internal fun heroHeaderCoverAlpha(p: Float): Float = heroHandoff(p)" in phm
        and "internal fun heroFlyingCoverAlpha(p: Float): Float = heroCoverAlpha(p)" in phm
        and "if (p.coerceIn(0f, 1f) >= HERO_CLIP_EPS) 1f else 0f" in phm
        and "LocalHeroSourceKey" in host and "heroSourceCover(key: String)" in host
        and "heroBackdropCoverReveal" not in host and "heroBackdropCoverReveal" not in online
        and 'heroSourceCover("lx:${playlist.id}")' in kuwo and 'heroSourceCover("kw:PLAYLIST:${playlist.id}")' in kuwo
        and 'heroSourceCover("kw:BOARD:${board.id}")' in kuwo and "heroSourceCover(originKey)" in kuwo
        and "heroSourceCover(playlist.id.toString())" in online
        and "heroSourceCover(playlist.id.toString())" in nx
        and "LocalHeroSourceKey provides heroSourceKey" in stack
        and "entry.heroSpec != null && (entry.leaving || entry.progress.value < HERO_CLIP_EPS)" in stack
        and "PlaylistHeroHost(entry.heroSpec, { entry.progress.value }) { pageSlot() }" in stack,
        "R3-FIX14/R3-FIX16：洛雪与网易云同一 Hero 时间线；飞行封面/页头封面二值单实例交接（p>=.9995 换手），源卡片封面转场期隐藏；详情页背景大图不再二值门控，随内容层与同源不透明玻璃底平滑显隐")
    # R3-FIX13：首页空闲调度降耗——跑马灯/迷你歌词/均衡器不再按 185Hz 逐帧跑，播放中封顶 30fps，暂停归零；后台富化每轮限量。
    budget = c.get("IdleCpuBudget.kt", "")
    comp = c.get("Components.kt", "")
    plp = c.get("PlayerLyricPreview.kt", "")
    vm = c.get("MainViewModel.kt", "")
    mi = app.find("private fun MiniMarqueeText"); marquee = app[mi:mi+2200] if mi >= 0 else ""
    ei = comp.find("internal fun EqualizerBars"); eq = comp[ei:ei+2600] if ei >= 0 else ""
    vi = vm.find("fun startComposerEnrichment"); enrich = vm[vi:vi+3200] if vi >= 0 else ""
    add("F-22", "HOME_ANIM_FRAME_MS = 33L" in budget and "MINI_LYRIC_CLOCK_MS = 33L" in budget
        and "EQUALIZER_FRAME_MS = 33L" in budget and "COMPOSER_ENRICH_BATCH = 8" in budget
        and "COMPOSER_ENRICH_IDLE_DELAY_MS = 30_000L" in budget
        and "withFrameNanos" not in marquee and "HOME_ANIM_FRAME_MS" in marquee and "playing: Boolean = false" in marquee
        and "playing = playback.isPlaying" in app and "if (reduce || sheetPresent || !playing)" in app
        and "withFrameNanos" not in eq and "EQUALIZER_FRAME_MS" in eq and "if (!playing && !moving) break" in eq
        and "intervalMs: Long = 0L" in plp and "if (intervalMs > 0L)" in plp and "kotlinx.coroutines.delay(intervalMs)" in plp
        and "MINI_LYRIC_CLOCK_MS" in app
        and "attempted >= budget.COMPOSER_ENRICH_BATCH" in enrich and "COMPOSER_ENRICH_IDLE_DELAY_MS" in enrich
        and "track.id !in deferred" in enrich,
        "R3-FIX13：首页跑马灯/迷你歌词时钟/均衡器不再 withFrameNanos 185Hz 空转，播放中 30fps 固定间隔、暂停/后台 0 唤醒；歌手作曲富化每轮最多 8 首、轮间 30s，避免启动连续扫全库")
    # R3-FIX14：主界面主题/动漫背景（星夜/网格渐变）不再让整屏主题层树和粒子场景按 185Hz vsync 重画。
    dg = c.get("DesignGallery.kt", ""); ldr = c.get("LockDesignRender.kt", ""); anime = c.get("AnimeBackdrop.kt", "")
    add("F-23", "AMBIENT_FRAME_MS = 33L" in budget and "AMBIENT_BACKGROUND_STREAMS = 2" in budget
        and "internal val LocalAmbientDesign" in ldr
        and "fun layerNeedsDesignClock(" in ldr and "clockDriven = remember(design.layers)" in ldr
        and "if (paused || !enabled) return@LaunchedEffect" in ldr
        and "delay(IdleCpuBudget.AMBIENT_FRAME_MS)" in ldr
        and "LocalAmbientDesign provides true" in dg
        and "ambient = true," in app and "ambient: Boolean = false" in anime
        and "val ambientMs = if (ambient) IdleCpuBudget.AMBIENT_FRAME_MS else 0L" in anime
        and "lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED)" in anime
        and 'LayerKind.ANIME -> AnimeBackdrop(layer.s("scene"), layer.b("night"), Modifier.fillMaxSize(), animated = layer.b("motion"), ambient = LocalAmbientDesign.current)' in ldr
        and 'val animatedByClock = anim != "none" || intro != "none" || react != "none"' in ldr
        and "val now = if (animatedByClock) clock.value else 0f" in ldr
        and "if (!static) LaunchedEffect(key, paused, ambient, enabled)" in ldr,
        "R3-FIX14：主题背景时钟（画布层/动漫粒子/时钟/唱片/进度）在主界面环境模式统一 30fps 固定间隔且按 RESUMED 门控，静态层不读 clock、纯静态主题 0 时钟；锁屏/播放页保持原逐帧")
    # R3-FIX15：单封面二值交接 + 源卡/背景封面隐藏 + 洛雪乐观开页。
    add("F-25", 'val key = "kw:PLAYLIST:$id"' in vm and "collection = seed, collectionId = key" in vm
        and "if (_kuwo.value.collectionId != key) return@launch" in vm
        and 'val key = "kw:BOARD:$id"' in vm
        and 'val key = "lxsearch:$platform:$type:$id"' in vm and "collectionId = key," in vm
        and "val collection = app.kuwo.playlist(id)\n                _kuwo.value = _kuwo.value.copy(collection = collection, collectionId =" not in vm
        and "if (!com.olbyine.music.ui.motion.SilkTuning.PREFETCH_ON_PRESS)" in vm,
        "R3-FIX15：洛雪在线歌单/榜单/搜索集合点击即用本地摘要铺页头并立即写 collectionId 启动 Hero，网络返回只替换曲目（带 collectionId 防回写竞态），不再等网络阻塞转场")
    add("F-26", "heroSourceCover(key: String)" in host and "alpha = 0f" in host
        and "heroBackdropCoverReveal" not in host and "heroBackdropCoverReveal" not in online
        and "if (shared.artworkOnPage()) drawContent()" not in np
        and "TrackArtwork(" in np and ".blur(80.dp, androidx.compose.ui.draw.BlurredEdgeTreatment.Rectangle)" in np
        and "Modifier.fillMaxSize().drawBehind { drawRect(base) }" in np
        and "Modifier.fillMaxSize().background(base)" not in np
        and "compositingStrategy = CompositingStrategy.Offscreen" in ps,
        "R3-FIX16：播放页 80dp 模糊氛围底恢复全程绘制，落定帧不再突现/消失；底色动画仍只在绘制阶段读取；Hero 源卡封面转场期隐藏，页头背景大图随内容层渐显")
    add("F-27", "HERO_PAGE_BACKDROP_ALPHA_SPAN = 0.08f" in toks
        and "HERO_PAGE_ALPHA_SPAN = 0.55f" in toks
        and "fun heroPageBackdropAlpha(p: Float): Float" in phm
        and "return smoothstep(q / HERO_PAGE_BACKDROP_ALPHA_SPAN)" in phm
        and "val heroBackdrop = Modifier.fillMaxSize().heroPageBackdropSurface()" in host
        and "heroBackdrop.graphicsLayer" in host and "alpha = heroPageBackdropAlpha(p)" in host
        and "if (inHeroHost) return this" in comp and "fun Modifier.heroPageBackdropSurface()" in comp
        and "PLAYER_GLASS_HANDOFF_SPAN = .08f" in pt
        and "PLAYER_GLASS_HANDOFF_SPAN = .46f" not in pt
        and "if (shared.artworkOnPage()) drawContent()" not in np,
        "R3-FIX16：Hero 页底/内容分层（背景 .08 快速铺满+内容 .55 慢淡入，背景先不透明杜绝网格文字重影）；播放卡片玻璃交接窗口 .46→.08，消除大尺寸半透明玻璃块；播放模糊氛围底恢复全程绘制")
    return checks

def unit_results(results_dir):
    cases = []
    for path in sorted(glob.glob(os.path.join(results_dir, "TEST-*.xml"))):
        try: root = ET.parse(path).getroot()
        except Exception: continue
        for tc in root.iter("testcase"):
            name = tc.attrib.get("name", ""); cls = tc.attrib.get("classname", "")
            fail = tc.find("failure") is not None or tc.find("error") is not None
            cases.append({"name": f"{cls.split('.')[-1]}.{name}", "status": "FAIL" if fail else "PASS"})
    return cases

def main():
    ap = argparse.ArgumentParser(); ap.add_argument("cmd", choices=["static","unit","judge"]); ap.add_argument("--out", default=""); ap.add_argument("--results", default=os.path.join(ROOT,"app/build/test-results/testDebugUnitTest"))
    a = ap.parse_args()
    if a.cmd == "static":
        checks = static_checks(); p = sum(1 for x in checks if x["status"]=="PASS")
        print(json.dumps({"passed": p, "total": len(checks), "checks": checks}, ensure_ascii=False, indent=2))
    elif a.cmd == "unit":
        cases = unit_results(a.results); p = sum(1 for x in cases if x["status"]=="PASS")
        print(json.dumps({"passed": p, "total": len(cases), "cases": cases}, ensure_ascii=False, indent=2))
    else:
        checks = static_checks(); cases = unit_results(a.results)
        print(json.dumps({"static_pass": sum(1 for x in checks if x["status"]=="PASS"), "static_total": len(checks),
                          "unit_pass": sum(1 for x in cases if x["status"]=="PASS"), "unit_total": len(cases),
                          "static": checks, "unit": cases}, ensure_ascii=False, indent=2))

if __name__ == "__main__":
    main()
