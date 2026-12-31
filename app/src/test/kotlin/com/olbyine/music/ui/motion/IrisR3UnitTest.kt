package com.olbyine.music.ui.motion

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import com.olbyine.music.ui.artworkMicroBounceScale
import com.olbyine.music.ui.playerContentAlpha
import com.olbyine.music.ui.playerArtworkRect
import com.olbyine.music.ui.playerBackdropAlpha
import com.olbyine.music.ui.playerMiniSurfaceAlpha
import com.olbyine.music.ui.playerMiniSurfaceRect
import com.olbyine.music.ui.PLAYER_GLASS_HANDOFF_SPAN
import com.olbyine.music.ui.fullCoverBlurStops
import com.olbyine.music.ui.FULL_COVER_TOP_SCRIM_ALPHA
import com.olbyine.music.ui.fullCoverFeatherStops
import com.olbyine.music.ui.fullCoverTopFeatherFraction
import com.olbyine.music.ui.fullCoverFadeStart
import com.olbyine.music.ui.playerContentOffsetY
import com.olbyine.music.ui.PLAYER_ARTWORK_SETTLE_P
import com.olbyine.music.ui.playerArtworkOnPage
import com.olbyine.music.ui.playerFlightArtworkAlpha
import com.olbyine.music.ui.playerPageArtworkAlpha
import com.olbyine.music.ui.stablePlayerTopInsetPx
import com.olbyine.music.ui.stablePlayerBottomInsetPx
import com.olbyine.music.ui.FULL_COVER_PAUSE_DIM
import com.olbyine.music.ui.fullCoverRestingDim
import com.olbyine.music.ui.playerArtworkDimAlpha
import com.olbyine.music.ui.playerPanelRect
import com.olbyine.music.ui.playerMiniChromeAlpha
import com.olbyine.music.ui.NETEASE_SKELETON_DELAY_MS
import com.olbyine.music.ui.sheetReleaseCloseMixed
import com.olbyine.music.ui.sheetReleaseClose
import com.olbyine.music.ui.playerSheetDragProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class IrisR3UnitTest {
    @Test fun u04_tokensAndSprings() {
        assertEquals(503.55f, irisPagePush().stiffness, .5f)
        assertEquals(322.27f, irisPagePop().stiffness, .5f)
        assertEquals(410.81f, irisPageGesture().stiffness, .5f)
        assertEquals(1f, PAGE_DAMPING, 0f)
        assertEquals(.0002f, PAGE_VISIBILITY, 0f)
        assertEquals(196f, irisSheetOpen().stiffness, .2f)
        assertEquals(272f, irisSheetClose().stiffness, .2f)
        assertEquals(169f, irisSheetReturn().stiffness, .2f)
        assertEquals(1.2f, SHEET_RETURN_DAMPING, 0f)
        assertEquals(72f, SHEET_OVERDRAG_LIMIT_DP, 0f)
        assertEquals(.55f, SHEET_OVERDRAG_COEFF, 0f)
        assertEquals(.30f, PAGE_PARALLAX, 0f)
        assertEquals(.5f, SCRIM_ALPHA, 0f)
        assertEquals(185, SCRIM_DURATION_MS)
        assertEquals(30, SCRIM_DELAY_MS)
        assertEquals(1f, irisPagePush().dampingRatio, 0f)
        assertEquals(.0002f, irisPagePush().visibilityThreshold, 0f)
    }

    @Test fun u05_flingFactorsAndPlan() {
        assertEquals(1f, flingDistanceFactor(2000f), 1e-6f)
        assertEquals(.8f, flingDistanceFactor(6000f), 1e-6f)
        assertEquals(.8f, flingDistanceFactor(10000f), 1e-6f)
        assertEquals(.4f, flingDistanceFactor(20000f), 1e-6f)
        assertEquals(1.3f, flingDurationFactor(1500f), 1e-6f)
        assertEquals(.8f, flingDurationFactor(6000f), 1e-6f)
        assertEquals(.8f, flingDurationFactor(10000f), 1e-6f)
        assertEquals(1.175f, flingDurationFactor(3000f), 1e-5f)
        assertEquals(.5f, flingDurationFactor(20000f), 1e-6f)
        val p1500 = computeFlingPlan(1500, 60f)
        val p3000 = computeFlingPlan(3000, 60f)
        val p9000 = computeFlingPlan(9000, 60f)
        assertTrue(p9000.distancePx < p3000.distancePx * 2.6f)
        assertTrue(p3000.distancePx > p1500.distancePx * 1.3f)
        val p60 = computeFlingPlan(3000, 60f)
        val p185 = computeFlingPlan(3000, 185f)
        assertTrue(abs(p60.distancePx - p185.distancePx) / p60.distancePx <= .02f)
        val s = p9000.at(50f, 0.0)
        val hit = p9000.hitEnd(50f)
        assertTrue(hit.speed >= 0f)
        if (s.speed > 1f) assertTrue(abs(hit.speed - s.speed) <= s.speed * .05f + 1f)
    }

    @Test fun u06_heroMath() {
        // R3-FIX16：页底玻璃背景在 .08 内独立铺满；内容层用 .55 慢曲线在干净底上淡入。
        assertEquals(0f, heroPageAlpha(0f), 1e-6f)
        assertEquals(.5f, heroPageAlpha(HERO_PAGE_ALPHA_SPAN * .5f), 1e-4f)
        assertEquals(1f, heroPageAlpha(HERO_PAGE_ALPHA_SPAN), 1e-5f)
        assertEquals(1f, heroPageAlpha(1f), 1e-6f)
        var prevPage = heroPageAlpha(0f)
        for (i in 1..100) {
            val a = heroPageAlpha(i / 100f)
            assertTrue(a >= prevPage - 1e-6f)
            assertTrue(a - prevPage <= .12f)
            prevPage = a
        }
        assertEquals(.08f, HERO_PAGE_BACKDROP_ALPHA_SPAN, 0f)
        assertEquals(.55f, HERO_PAGE_ALPHA_SPAN, 0f)
        assertEquals(0f, heroPageBackdropAlpha(0f), 1e-6f)
        assertEquals(.5f, heroPageBackdropAlpha(HERO_PAGE_BACKDROP_ALPHA_SPAN * .5f), 1e-4f)
        assertEquals(1f, heroPageBackdropAlpha(HERO_PAGE_BACKDROP_ALPHA_SPAN), 1e-5f)
        assertEquals(1f, heroPageBackdropAlpha(1f), 1e-6f)
        var prevBackdrop = heroPageBackdropAlpha(0f)
        for (i in 1..100) {
            val a = heroPageBackdropAlpha(i / 100f)
            assertTrue(a >= prevBackdrop - 1e-6f)
            assertTrue(a - prevBackdrop <= .25f)
            prevBackdrop = a
        }
        // 首帧（30fps p≈.075）背景几乎不透明而内容仍几乎不可见：不会出现网格与页内文字叠影。
        assertTrue(heroPageBackdropAlpha(.075f) > .9f)
        assertTrue(heroPageAlpha(.075f) < .06f)
        assertTrue(heroPageBackdropAlpha(.08f) > .999f)
        assertTrue(heroPageAlpha(.08f) < .06f)

        assertEquals(0f, heroChromeAlpha(0f), 1e-6f)
        assertEquals(0f, heroChromeAlpha(.06f), 1e-6f)
        assertTrue(heroChromeAlpha(.25f) in .60f.. .80f)
        assertEquals(1f, heroChromeAlpha(.36f), 1e-5f)
        assertEquals(1f, heroChromeAlpha(1f), 1e-6f)
        var prevA = heroChromeAlpha(0f)
        for (i in 1..100) {
            val a = heroChromeAlpha(i / 100f)
            assertTrue(a >= prevA - 1e-6f)
            assertTrue(a - prevA <= .06f)
            prevA = a
        }

        assertEquals(0f, heroRowAlpha(0f, 0), 1e-6f)
        assertTrue(heroRowAlpha(.25f, 0) in .05f.. .35f)
        assertTrue(heroRowAlpha(.6f, 0) >= .5f)
        assertEquals(1f, heroRowAlpha(1f, 0), 1e-5f)
        assertTrue(heroRowTranslationY(.5f, 3, 3f) <= 12f * 3f)
        assertEquals(0f, heroRowTranslationY(1f, 3, 3f), 1e-5f)
        assertEquals(0f, heroHandoff(.86f), 1e-6f)
        assertEquals(1f, heroHandoff(1f), 1e-6f)
        assertEquals(0f, smoothstep(-1f), 0f)
        assertEquals(1f, smoothstep(2f), 1f)
        assertEquals(.5f, smoothstep(.5f), 1e-5f)
    }

    @Test fun u29_heroSpecIsHostAgnostic() {
        // R3-FIX14：删除按宿主分叉的显现模式；两端共用 sharedPlaylistHeroSpec，时间线完全同源。
        val origin = PlaylistOrigin("lx:1", Rect(0f, 0f, 100f, 100f), Rect(10f, 10f, 90f, 90f), "cover.jpg", 1L)
        val kuwo = sharedPlaylistHeroSpec("lx:1", origin, origin.coverUrl)
        val netease = sharedPlaylistHeroSpec("ncm:1", origin, origin.coverUrl)
        assertEquals(kuwo.copy(playlistId = "ncm:1"), netease)
        assertEquals(0f, heroPageAlpha(0f), 1e-6f)
        assertEquals(1f, heroPageAlpha(HERO_PAGE_ALPHA_SPAN), 1e-5f)
        assertEquals(1f, heroPageAlpha(.55f), 1e-5f)
        assertEquals(0f, heroChromeAlpha(0f), 1e-6f)
        assertEquals(0f, heroRowAlpha(0f, 0), 1e-6f)
        // 展开首帧由飞行封面完整接住源卡，页头真实封面在 p>=0.9995 二值接手。
        assertEquals(1f, heroFlyingCoverAlpha(0f), 1e-6f)
        assertEquals(0f, heroHeaderCoverAlpha(.86f), 1e-6f)
        assertEquals(1f, heroHeaderCoverAlpha(1f), 1e-6f)
    }

    @Test fun u07_originWhitelist() {
        val anchors = CoverAnchorState()
        anchors.record("card", Rect(1f, 2f, 3f, 4f))
        anchors.record("bogus", Rect(9f, 9f, 9f, 9f))
        assertEquals(Rect(1f, 2f, 3f, 4f), anchors.card)
        assertEquals(null, anchors.header)
        anchors.record("header", Rect(5f, 6f, 7f, 8f))
        assertEquals(Rect(5f, 6f, 7f, 8f), anchors.resolve(preferHeader = true))
        assertEquals(Rect(1f, 2f, 3f, 4f), anchors.resolve(preferHeader = false))
        assertNull(anchors.page)
    }

    @Test fun u08_playerMath() {
        assertEquals(0f, playerContentAlpha(0f), 1e-6f)
        assertEquals(0f, playerContentAlpha(.12f), 1e-5f)
        assertTrue(playerContentAlpha(.29f) in .45f.. .55f)
        assertEquals(1f, playerContentAlpha(.46f), 1e-5f)
        var prevA = playerContentAlpha(0f)
        for (i in 1..60) {
            val a = playerContentAlpha(i / 60f)
            assertTrue(a - prevA <= .1f + 1e-4f)
            prevA = a
        }
        // R3-FIX7：飞行封面/页面封面二选一，alpha 只为 0/1 且从不同时为 1（不交叉淡入、不叠加）。
        for (i in 0..100) {
            val p = i / 100f
            val page = playerPageArtworkAlpha(p, false)
            val flight = playerFlightArtworkAlpha(p, false)
            assertTrue(page == 0f || page == 1f)
            assertTrue(flight == 0f || flight == 1f)
            assertEquals(1f, page + flight, 0f)
            assertTrue(page * flight == 0f)
        }
        assertEquals(0f, playerPageArtworkAlpha(.86f, false), 0f)
        assertEquals(1f, playerPageArtworkAlpha(1f, false), 0f)
        assertEquals(0f, playerFlightArtworkAlpha(1f, false), 0f)
        val mini = Rect(40f, 1500f, 1040f, 1760f)
        val full = playerPanelRect(1f, mini, 1080f, 1920f)
        assertEquals(0f, full.left, 1e-3f)
        assertEquals(0f, full.top, 1e-3f)
        assertEquals(1080f, full.right, 1e-3f)
        assertEquals(1920f, full.bottom, 1e-3f)
        val panel0 = playerPanelRect(0f, mini, 1080f, 1920f)
        assertEquals(mini, panel0)
    }

    @Test fun u11_overdragAndBounce() {
        val z = playerOverdragLayers(100f, 3f, dragging = false, raw = 1.5f)
        assertEquals(0f, z.backgroundPx, 0f)
        val one = playerOverdragLayers(100f, 3f, dragging = true, raw = 1.0f)
        assertEquals(0f, one.backgroundPx, 0f)
        val l = playerOverdragLayers(180f, 3f, dragging = true, raw = 1.5f)
        assertEquals(12f, l.backgroundPx / 3f, 1e-3f)
        assertEquals(18f, l.contentPx / 3f, 1e-3f)
        assertEquals(32f, l.artworkPx / 3f, 1e-3f)
        assertEquals(.25f, PLAYER_OVERDRAG_BG_GAIN, 0f)
        assertEquals(.55f, PLAYER_OVERDRAG_CONTENT_GAIN, 0f)
        assertEquals(1f, PLAYER_OVERDRAG_ARTWORK_GAIN, 0f)
        assertEquals(1f, artworkMicroBounceScale(0f), 0f)
        assertEquals(1f, artworkMicroBounceScale(.6f), 0f)
        assertEquals(1f, artworkMicroBounceScale(.2f, reduceMotion = true), 0f)
        assertEquals(1f, artworkMicroBounceScale(.2f, enabled = false), 0f)
        var peak = 1f
        for (i in 1..100) {
            val s = artworkMicroBounceScale(i / 1000f)
            if (s > peak) peak = s
            assertTrue(s <= 1.0151f && s >= .999f)
        }
        assertTrue(peak >= 1.003f && peak <= 1.0151f)
    }

    @Test fun u10_sheetReleaseMixed() {
        assertTrue(sheetReleaseClose(.4999f))
        assertFalse(sheetReleaseClose(.5f))
        assertFalse(sheetReleaseCloseMixed(1.05f, 2000f, 3f))
        assertTrue(sheetReleaseCloseMixed(.9f, 2200f, 3f))
        assertFalse(sheetReleaseCloseMixed(.55f, -2200f, 3f))
        assertTrue(sheetReleaseCloseMixed(.4f, 0f, 3f))
        val p = playerSheetDragProgress(1f, -300f, 18f, 1500f, 216f)
        assertTrue(p > 1.05f && p < 1.4f)
        assertTrue(abs(SHEET_OVERDRAG_LIMIT_DP - 72f) < 1e-4f)
        assertEquals(1.0066f, playerSheetDragProgress(1f, 0f, 18f, 1500f), .001f)
    }

    @Test fun u12_exposeColorAndCache() {
        assertNull(exposeColorFrom(IntArray(0), true, Color.Black))
        assertNull(exposeColorFrom(intArrayOf(0xFF050505.toInt(), 0xFFFAFAFA.toInt()), true, Color.Black))
        val pixels = IntArray(64) { 0xFF3366CC.toInt() }
        val darkBg = Color(0.05f, 0.05f, 0.06f)
        val c1 = exposeColorFrom(pixels, true, darkBg)
        val c2 = exposeColorFrom(pixels, true, darkBg)
        assertNotNull(c1)
        assertEquals(c1, c2)
        assertTrue(c1!!.alpha == 1f)
        val l = (maxOf(c1.red, c1.green, c1.blue) + minOf(c1.red, c1.green, c1.blue)) / 2f
        assertTrue(l in .09f.. .24f)
        val light = exposeColorFrom(pixels, false, Color(0.95f, 0.95f, 0.95f))
        assertNotNull(light)
        val l2 = (maxOf(light!!.red, light.green, light.blue) + minOf(light.red, light.green, light.blue)) / 2f
        assertTrue(l2 in .80f.. .94f)
        val cache = ExposeColorCache(limit = 2)
        cache.put("a", Color.Red); cache.put("b", Color.Green); cache.put("c", Color.Blue)
        assertEquals(Color.Blue, cache.get("c")); assertEquals(null, cache.get("a"))
    }

    @Test fun u14_heroRevealNoWholePageFade() {
        // R3-FIX14：两端都走同一整页渐显 + chrome/row stagger；不再按宿主分支。
        assertEquals(0f, heroPageAlpha(0f), 1e-6f)
        assertEquals(0f, heroChromeAlpha(0f), 1e-6f)
        assertEquals(0f, heroChromeAlpha(.06f), 1e-6f)
        assertEquals(1f, heroPageAlpha(HERO_PAGE_ALPHA_SPAN), 1e-5f)
        assertEquals(1f, heroChromeAlpha(.36f), 1e-5f)
        assertEquals(1f, heroChromeAlpha(.6f), 0f)
        // Hero 宿主内转场全程保持真实玻璃底；非 Hero 才允许走转场 bypass。
        assertFalse(heroPageSurfaceBypass(true, true))
        assertTrue(heroPageSurfaceBypass(true, false))
        assertFalse(heroPageSurfaceBypass(false, false))
        assertEquals(0f, heroHandoff(.5f), 0f)
        assertEquals(0f, heroHandoff(.86f), 1e-6f)
        assertTrue(heroCoverAlpha(.88f) in 0f..1f)
        assertTrue(heroCoverAlpha(.88f) + heroHandoff(.88f) == 1f)
        assertEquals(0f, heroCoverAlpha(.9995f), 1e-3f)
        val origin = Rect(10f, 20f, 110f, 120f)
        val target = Rect(60f, 80f, 160f, 180f)
        val mid = lerpRect(origin, target, .5f)
        assertEquals(35f, mid.left, 1e-4f)
        assertEquals(50f, mid.top, 1e-4f)
    }

    @Test fun u15_overscrollSoftCritical() {
        assertEquals(140f, SpringReturn.Stiffness, 0f)
        assertEquals(1f, SpringReturn.Damping / (2f * kotlin.math.sqrt(SpringReturn.Stiffness)), .001f)
        val spring = SpringReturn(120f, 0f)
        var prev = 120f
        for (i in 1..120) {
            val x = spring.position(i / 60f)
            assertTrue(x >= -.01f && x <= prev + .001f)
            prev = x
        }
        assertTrue(spring.position(.05f) > 40f)
        assertTrue(abs(spring.position(.6f)) <= 2f)
        assertTrue(abs(spring.position(1f)) < .05f)
        val thrown = SpringReturn(0f, 1000f)
        var peak = 0f
        for (i in 0..600) {
            val x = thrown.position(i / 600f)
            if (x > peak) peak = x
        }
        assertEquals(1000f * SpringReturn.PeakPerSpeed, peak, .5f)
    }

    @Test fun u16_sheetContentFollowsCardTop() {
        // 内容层随卡片顶边平移：p=0 在迷你条顶，p=.5 居中，p=1 归零；与 header 始终同一坐标系。
        assertEquals(900f, playerContentOffsetY(0f, 900f), 0f)
        assertEquals(450f, playerContentOffsetY(.5f, 900f), 1e-4f)
        assertEquals(0f, playerContentOffsetY(1f, 900f), 0f)
        assertEquals(0f, playerContentOffsetY(1.2f, 900f), 0f)
        assertEquals(900f, playerContentOffsetY(-.2f, 900f), 0f)
        // R3-FIX7/8：落定前（p<1）页面封面整块不绘制，只有飞行封面；p=1 落定后飞行封面临界关掉。
        assertTrue(playerArtworkOnPage(1f, false))
        assertFalse(playerArtworkOnPage(.97f, false))
        assertFalse(playerArtworkOnPage(.995f, false))
        assertFalse(playerArtworkOnPage(.998f, false))
        assertFalse(playerArtworkOnPage(.999f, false))
        assertFalse(playerArtworkOnPage(.9999f, false))
        assertEquals(1f, playerFlightArtworkAlpha(.97f, false), 0f)
        assertEquals(0f, playerPageArtworkAlpha(.97f, false), 0f)
    }

    @Test fun u17_lxHeroOriginCarriesCoverAndRouteKey() {
        PlaylistOriginCache.clear()
        val card = Rect(10f, 20f, 100f, 120f)
        val cover = Rect(15f, 25f, 95f, 105f)
        PlaylistOriginCache.record("lx:demo", card, cover, "cover.jpg", 123L)
        val origin = PlaylistOriginCache.get("lx:demo")
        assertNotNull(origin)
        assertEquals(card, origin!!.cardRect)
        assertEquals(cover, origin.coverRect)
        assertEquals("cover.jpg", origin.coverUrl)
        PlaylistOriginCache.clear()
    }

    @Test fun u18_heroHasNoOuterFrameAndPageFadesIn() {
        // R3-FIX4：取消外层整页框/裁剪/缩放；整页只做透明度浮现，封面只做一段连续飞行，
        // .86 后锁在页头封面最终位置，与 heroCoverReveal 同点交接。
        val coverOrigin = Rect(24f, 300f, 162f, 438f)
        val targetLocal = Rect(20f, 84f, 132f, 196f)
        fun flight(p: Float): Rect {
            val travel = smoothstep((p / SHEET_HANDOFF_START).coerceIn(0f, 1f))
            return lerpRect(coverOrigin, targetLocal, travel)
        }
        assertEquals(coverOrigin, flight(0f))
        var prev = flight(0f)
        var maxStep = 0f
        for (i in 1..100) {
            val cur = flight(i / 100f)
            val step = maxOf(abs(cur.left - prev.left), abs(cur.top - prev.top), abs(cur.right - prev.right), abs(cur.bottom - prev.bottom))
            if (step > maxStep) maxStep = step
            assertTrue(step < 20f)
            prev = cur
        }
        assertTrue(maxStep > 0.1f)
        assertEquals(targetLocal, flight(SHEET_HANDOFF_START))
        assertEquals(targetLocal, flight(1f))
        assertEquals(0f, heroPageAlpha(0f), 1e-6f)
        assertEquals(1f, heroPageAlpha(HERO_PAGE_ALPHA_SPAN), 1e-5f)
        assertEquals(1f, heroPageAlpha(1f), 1e-6f)
        assertEquals(1f, heroPageAlpha(0f) + heroFlyingCoverAlpha(0f), 1e-6f)
        assertTrue(heroCoverAlpha(.86f) == 1f)
        assertTrue(heroCoverAlpha(.9995f) <= .001f)
    }

    @Test fun u19_playerMiniChromeFadesBeforePageChromeEnters() {
        // R3-FIX3：迷你条 chrome 在 .02→.16 先淡出，页面内容 .12→.46 才淡入，杜绝双标题/控件叠影。
        assertEquals(1f, playerMiniChromeAlpha(0f), 1e-6f)
        assertEquals(1f, playerMiniChromeAlpha(.02f), 1e-6f)
        assertEquals(0f, playerMiniChromeAlpha(.16f), 1e-5f)
        assertEquals(0f, playerMiniChromeAlpha(.5f), 1e-6f)
        assertEquals(0f, playerMiniChromeAlpha(1f), 1e-6f)
        var prev = playerMiniChromeAlpha(.02f)
        for (i in 1..14) {
            val a = playerMiniChromeAlpha(.02f + i * .01f)
            assertTrue(a <= prev + 1e-5f)
            assertTrue(prev - a <= .12f)
            prev = a
        }
        for (i in 0..100) {
            val p = i / 100f
            assertTrue(playerMiniChromeAlpha(p) + playerContentAlpha(p) <= 1.0001f)
        }
        assertEquals(.06f, SHEET_BG_ALPHA_GATE, 1e-6f)
    }

    @Test fun u20_neteaseSkeletonDelayAndCoverKeyAligned() {
        // R3-FIX15：网络歌单首帧即骨架（延迟 0），展开期不再先白屏数百毫秒再整块 pop-in。
        assertEquals(0L, NETEASE_SKELETON_DELAY_MS)
        PlaylistOriginCache.clear()
        val card = Rect(1f, 2f, 100f, 120f)
        val cover = Rect(5f, 6f, 95f, 106f)
        PlaylistOriginCache.record("ncm-1", card, cover, "https://p1.music.126.net/a.jpg", 9L)
        val origin = PlaylistOriginCache.get("ncm-1")
        assertNotNull(origin)
        assertEquals("https://p1.music.126.net/a.jpg", origin!!.coverUrl)
        PlaylistOriginCache.clear()
    }

    @Test fun u13_touchMotionMath() {
        assertEquals(.8886f, TouchMotionMath.pressedScale(40f, 40f, 1f), .005f)
        assertEquals(.9095f, TouchMotionMath.pressedScale(56f, 56f, 1f), .005f)
        assertEquals(.946f, TouchMotionMath.pressedScale(92f, 92f, 1f), .005f)
        assertEquals(.97f, TouchMotionMath.pressedScale(160f, 160f, 1f), .03f)
        assertTrue(TouchMotionMath.usesWideSprings(328f, 56f))
        assertFalse(TouchMotionMath.usesWideSprings(56f, 56f))
        val t = TouchMotionMath.translation(1e9f, 1f)
        assertTrue(abs(t - 28f) <= .05f)
        val (sx, sy) = TouchMotionMath.deform(80f, 20f, 80f, 60f, 1f)
        assertTrue(sx <= 1.2f && sx * sy in .98f..1.02f)
        assertEquals(.65f, TouchMotionDefaults.HandUpSmall.bounce, 1e-5f)
        assertEquals(.42f, TouchMotionDefaults.HandUpSmall.duration, 1e-5f)
        assertEquals(.65f, TouchMotionDefaults.HandUpLarge.bounce, 1e-5f)
        assertEquals(.45f, TouchMotionDefaults.HandUpLarge.duration, 1e-5f)
        assertEquals(1f, TouchSpring(0f, .25f).dampingRatio, 0f)
        assertEquals(.35f, TouchSpring(.65f, .42f).dampingRatio, 1e-5f)
    }

    @Test fun u21_coverFlightEdgesAreMonotonicAndTopLeftPivotLandsExactly() {
        // R3-FIX5：248px 卡片封面→178px 页头封面，若仍绕中心缩放，视觉框会在落位时偏移 (248-178)/2=35px；
        // 改为左上角轴心后，视觉框 == 飞行矩形，四条边单调逼近目标、无过冲，.86 精确落位。
        val origin = Rect(24f, 640f, 272f, 888f)
        val target = Rect(34f, 156f, 212f, 334f)
        val centerPivotDrift = (origin.width - target.width) / 2f
        assertTrue(centerPivotDrift > 30f)
        assertTrue(rectDistance(target.translate(centerPivotDrift, centerPivotDrift), target) > 60f)
        fun flight(p: Float): Rect =
            lerpRect(origin, target, smoothstep((p / SHEET_HANDOFF_START).coerceIn(0f, 1f)))
        var prev = flight(0f)
        assertEquals(origin, prev)
        for (i in 1..100) {
            val cur = flight(i / 100f)
            assertTrue(cur.left >= prev.left - 1e-4f)
            assertTrue(cur.top <= prev.top + 1e-4f)
            assertTrue(cur.right <= prev.right + 1e-4f)
            assertTrue(cur.bottom <= prev.bottom + 1e-4f)
            val step = maxOf(
                abs(cur.left - prev.left), abs(cur.top - prev.top),
                abs(cur.right - prev.right), abs(cur.bottom - prev.bottom),
            )
            assertTrue(step < 25f)
            prev = cur
        }
        assertEquals(target, flight(SHEET_HANDOFF_START))
        assertEquals(target, flight(1f))
    }

    @Test fun u22_playerArtworkAndCardFollowSameLinearProgress() {
        // R3-FIX6：旧版 size=p²/center=p³/bottom=p^2.75 让封面滞后于卡片；现在封面四边与卡片同 p 线性推进。
        val miniCard = Rect(24f, 1040f, 556f, 1180f)
        val miniArt = Rect(48f, 1080f, 140f, 1172f)
        val fullArt = Rect(0f, 210f, 580f, 790f)
        for (i in 0..20) {
            val p = i / 20f
            val card = playerPanelRect(p, miniCard, 580f, 1280f)
            val art = playerArtworkRect(p, miniArt, fullArt)
            assertEquals(24f + (0f - 24f) * p, card.left, 1e-3f)
            assertEquals(miniCard.top * (1f - p), card.top, 1e-3f)
            assertEquals(miniArt.left + (fullArt.left - miniArt.left) * p, art.left, 1e-3f)
            assertEquals(miniArt.top + (fullArt.top - miniArt.top) * p, art.top, 1e-3f)
            assertEquals(miniArt.width + (fullArt.width - miniArt.width) * p, art.width, 1e-3f)
            assertEquals(miniArt.height + (fullArt.height - miniArt.height) * p, art.height, 1e-3f)
            // 飞行封面顶边的推进比例 == 卡片顶边的推进比例（同一进度驱动）
            assertEquals(p, (art.top - miniArt.top) / (fullArt.top - miniArt.top), 1e-4f)
            assertEquals(p, 1f - card.top / miniCard.top, 1e-4f)
        }
        assertEquals(miniArt, playerArtworkRect(0f, miniArt, fullArt))
        assertEquals(fullArt, playerArtworkRect(1f, miniArt, fullArt))
    }

    @Test fun u23_coverFeatherExistsFromFirstFrameAndMatchesPage() {
        // R3-FIX6：全屏封面羽化 stops 从第一帧起就可用；上缘淡出、底部渐变到透明，中段保持不透明。
        val top = fullCoverTopFeatherFraction(44f, 580f)
        val bottom = fullCoverFadeStart(116f, 580f)
        assertTrue(top > .05f && top < .09f)
        assertEquals(.8f, bottom, 1e-4f)
        val stops = fullCoverFeatherStops(top, bottom)
        assertTrue(stops.size >= 20)
        assertEquals(0f, stops.first().first, 1e-5f)
        assertEquals(0f, stops.first().second.alpha, 1e-4f)
        assertEquals(1f, stops.last().first, 1e-5f)
        assertEquals(0f, stops.last().second.alpha, 1e-4f)
        val mid = stops.minBy { abs(it.first - .5f) }
        assertTrue(mid.second.alpha > .99f)
        // 非全屏播放页（bottomStart=1）不带羽化，保持原样
        val plain = fullCoverFeatherStops(0f, 1f)
        assertEquals(1, plain.size)
        assertEquals(1f, plain[0].second.alpha, 0f)
        assertEquals(0f, fullCoverTopFeatherFraction(0f, 580f), 0f)
        assertEquals(.45f, fullCoverFadeStart(null, 580f), 0f)
    }

    @Test fun u24_playerSurfaceHandoffHasNoWhiteGapFrame() {
        // R3-FIX16：收起终末/展开起始的玻璃交接仍在 p=0→.08 连续完成，但窗口收紧到 .08：
        // p=0 底色=0/玻璃=1 与静态迷你条一致；p≥.08 不透明底色覆盖后关闭玻璃层，
        // 不再出现 R3-FIX15 录屏里 427-428 帧整张大卡片半透明、网格透出的“玻璃块”。
        assertEquals(1f, playerMiniSurfaceAlpha(0f), 0f)
        assertEquals(0f, playerBackdropAlpha(0f), 0f)
        for (p in listOf(.0001f, .01f, .03f, .039f, .079f)) {
            assertEquals(1f, playerMiniSurfaceAlpha(p), 0f)
            assertTrue(playerBackdropAlpha(p) in 0f..1f)
            assertTrue(playerBackdropAlpha(p) < 1f)
        }
        assertEquals(1f, playerBackdropAlpha(.08f), 1e-5f)
        assertEquals(1f, playerBackdropAlpha(.1f), 1e-5f)
        assertEquals(1f, playerBackdropAlpha(.5f), 1e-5f)
        assertEquals(1f, playerBackdropAlpha(1f), 1e-5f)
        assertEquals(0f, playerMiniSurfaceAlpha(.08f), 0f)
        assertEquals(0f, playerMiniSurfaceAlpha(.1f), 0f)
        assertEquals(0f, playerMiniSurfaceAlpha(1f), 0f)
        assertEquals(1f, playerMiniSurfaceAlpha(-.2f), 0f)
        assertEquals(1f, playerBackdropAlpha(1.5f), 0f)
        assertEquals(0f, playerBackdropAlpha(-.2f), 0f)
        // 30fps 展开首帧 p≈.075 时背景 alpha 已接近 1，只有迷你条大小附近的玻璃，不再整卡透明。
        assertTrue(playerBackdropAlpha(.075f) > .9f)
    }

    @Test fun u25_singleArtworkInstanceAcrossExpandDragAndOverdrag() {
        // R3-FIX7：展开全程 + 收回起手拖拽 + 越界拖拽都只能有一个封面实例。
        for (dragging in listOf(false, true)) {
            for (p in listOf(-.2f, 0f, .2f, .5f, .86f, .97f, .985f, .995f, .998f, .9989f, .999f, .9999f)) {
                assertFalse("p=$p dragging=$dragging", playerArtworkOnPage(p, dragging))
                assertEquals(1f, playerFlightArtworkAlpha(p, dragging), 0f)
                assertEquals(0f, playerPageArtworkAlpha(p, dragging), 0f)
            }
        }
        // 完全展开但手还在拖（收回起手）：立刻切回飞行封面，不能出现 1 帧双封面或空窗。
        assertFalse(playerArtworkOnPage(1f, true))
        assertEquals(1f, playerFlightArtworkAlpha(1f, true), 0f)
        assertEquals(0f, playerPageArtworkAlpha(1f, true), 0f)
        // 落定：只画页面封面，飞行 overlay 归零；越界回弹（p>1 未拖拽）也由页面封面持有。
        assertTrue(playerArtworkOnPage(1f, false))
        assertTrue(playerArtworkOnPage(1.1f, false))
        assertEquals(0f, playerFlightArtworkAlpha(1f, false), 0f)
        assertEquals(1f, playerPageArtworkAlpha(1f, false), 0f)
        // R3-FIX8：阈值收紧到精确 1f，弹簧写入 1f 的落定帧飞行矩形与页面矩形零残差，禁止末帧跳变。
        assertEquals(1f, PLAYER_ARTWORK_SETTLE_P, 0f)
        for (i in 0..200) {
            val p = i / 100f
            for (d in listOf(false, true)) {
                val f = playerFlightArtworkAlpha(p, d)
                val g = playerPageArtworkAlpha(p, d)
                assertTrue(f * g == 0f)
                assertEquals(1f, f + g, 0f)
            }
        }
    }

    @Test fun u26_stablePlayerInsetsIgnoreBarVisibilityAndCutout() {
        // R3-FIX8：布局安全区不能跟随可见性 insets 跳变：状态栏隐藏时仍有挖孔高度，显隐状态栏高度取最大。
        assertEquals(72, stablePlayerTopInsetPx(72, 0))
        assertEquals(40, stablePlayerTopInsetPx(0, 40))
        assertEquals(72, stablePlayerTopInsetPx(72, 40))
        assertEquals(40, stablePlayerTopInsetPx(40, 40))
        assertEquals(0, stablePlayerTopInsetPx(-1, -2))
        assertEquals(48, stablePlayerBottomInsetPx(48))
        assertEquals(0, stablePlayerBottomInsetPx(-3))
    }

    @Test fun u28_artworkDimFollowsSameProgressWithoutHandoffJump() {
        // R3-FIX9：封面压暗从 0 随同一进度 p 线性到静止值；飞行→页面换手同帧压暗相等，禁止突暗 18%。
        assertEquals(.18f, FULL_COVER_PAUSE_DIM, 0f)
        assertEquals(.18f, fullCoverRestingDim(false), 0f)
        assertEquals(0f, fullCoverRestingDim(true), 0f)
        assertEquals(0f, playerArtworkDimAlpha(0f, .18f), 0f)
        assertEquals(.09f, playerArtworkDimAlpha(.5f, .18f), 1e-6f)
        assertEquals(.18f, playerArtworkDimAlpha(1f, .18f), 1e-6f)
        assertEquals(0f, playerArtworkDimAlpha(.8f, 0f), 0f)
        var prev = playerArtworkDimAlpha(0f, .18f)
        for (i in 1..200) {
            val d = playerArtworkDimAlpha(i / 200f, .18f)
            assertTrue(d >= prev - 1e-7f)
            assertTrue(d - prev <= .001f)
            prev = d
        }
        // p=0.9999 飞行压暗与 p=1 页面静止压暗残差 < 0.0001（视觉完全连续）。
        assertTrue(abs(playerArtworkDimAlpha(.9999f, .18f) - .18f) < 1e-4f)
        // 越界进度夹紧在 [0,1]
        assertEquals(.18f, playerArtworkDimAlpha(1.4f, .18f), 1e-6f)
        assertEquals(0f, playerArtworkDimAlpha(-.4f, .18f), 0f)
    }

    @Test fun u27_artworkHandoffAtExactOneHasZeroGeometryResidual() {
        // R3-FIX8：p=1 的飞行矩形必须与页面目标矩形完全重合，避免 .9999→1 仍有残余位移。
        val mini = Rect(40f, 1040f, 166f, 1166f)
        val full = Rect(0f, 216f, 580f, 796f)
        val atOne = playerArtworkRect(1f, mini, full)
        assertEquals(full.left, atOne.left, 0.01f)
        assertEquals(full.top, atOne.top, 0.01f)
        assertEquals(full.right, atOne.right, 0.01f)
        assertEquals(full.bottom, atOne.bottom, 0.01f)
        assertTrue(playerArtworkOnPage(1f, false))
        assertFalse(playerArtworkOnPage(.9999f, false))
        assertEquals(1f, playerPageArtworkAlpha(1f, false), 0f)
        assertEquals(0f, playerFlightArtworkAlpha(1f, false), 0f)
    }

    @Test fun u29_collapseBackdropGlassCrossfadeIsMonotonicAndExact() {
        // R3-FIX16：收起终末底色按 smoothstep 单调淡出、玻璃表面几何同卡片矩形连续变化，终末与定格零差；
        // 交接窗口收紧到 .08，只在迷你条尺寸附近露玻璃，避免大尺寸半透明块。
        assertEquals(.08f, PLAYER_GLASS_HANDOFF_SPAN, 0f)
        assertEquals(0f, playerBackdropAlpha(0f), 0f)
        assertEquals(0f, playerBackdropAlpha(-.4f), 0f)
        assertEquals(.5f, playerBackdropAlpha(PLAYER_GLASS_HANDOFF_SPAN / 2f), 1e-5f)
        assertEquals(1f, playerBackdropAlpha(PLAYER_GLASS_HANDOFF_SPAN), 1e-5f)
        var prev = playerBackdropAlpha(0f)
        for (i in 1..200) {
            val a = playerBackdropAlpha(i / 200f * PLAYER_GLASS_HANDOFF_SPAN)
            assertTrue(a >= prev - 1e-7f)
            assertTrue(a - prev <= .01f)
            prev = a
        }
        // 弹簧尾帧 p≈0 时底色已完全让位，不会在落定后突然换面
        assertTrue(playerBackdropAlpha(.001f) < .001f)
        assertEquals(1f, playerMiniSurfaceAlpha(.001f), 0f)
        assertEquals(1f, playerMiniSurfaceAlpha(0f), 0f)
        // 玻璃层几何始终铺满卡片矩形；p=0 精确等于迷你条最终矩形（与定格同尺寸同位置）
        val mini = Rect(48f, 1058f, 532f, 1146f)
        val hostW = 580f; val hostH = 1280f
        val atZero = playerMiniSurfaceRect(0f, mini, hostW, hostH)
        assertEquals(mini.left, atZero.left, 0f)
        assertEquals(mini.top, atZero.top, 0f)
        assertEquals(mini.right, atZero.right, 0f)
        assertEquals(mini.bottom, atZero.bottom, 0f)
        val atHalf = playerMiniSurfaceRect(.23f, mini, hostW, hostH)
        val panel = playerPanelRect(.23f, mini, hostW, hostH)
        assertEquals(panel.left, atHalf.left, 0f)
        assertEquals(panel.top, atHalf.top, 0f)
        assertEquals(panel.right, atHalf.right, 0f)
        assertEquals(panel.bottom, atHalf.bottom, 0f)
        // 终末→定格连续：p=.0001 与 p=0 的矩形差 < 1px
        val nearZero = playerMiniSurfaceRect(.0001f, mini, hostW, hostH)
        assertTrue(abs(nearZero.top - mini.top) < 1f)
        assertTrue(abs(nearZero.bottom - mini.bottom) < 1f)
    }

    @Test fun u30_coverBlurBandAndTopScrimSharedByPageAndFlight() {
        // R3-FIX11：飞行封面与页面封面共用同一底部渐进模糊遮罩/顶栏暗角，展开末段换手无质地/亮度跳变。
        val stops = fullCoverBlurStops(.8f)
        assertTrue(stops.size >= 7)
        assertEquals(0f, stops.first().first, 1e-5f)
        assertEquals(0f, stops.first().second.alpha, 1e-5f)
        assertEquals(1f, stops.last().first, 1e-5f)
        assertEquals(1f, stops.last().second.alpha, 1e-5f)
        var prevAlpha = 0f
        for ((t, c) in stops) {
            assertTrue(t in 0f..1f)
            assertTrue(c.alpha >= prevAlpha - 1e-5f)
            prevAlpha = c.alpha
        }
        assertTrue(stops.any { abs(it.first - .8f) < 1e-4f })
        assertEquals(.22f, FULL_COVER_TOP_SCRIM_ALPHA, 0f)
        val startAt45 = fullCoverBlurStops(.45f)
        assertTrue(startAt45.any { abs(it.first - .45f) < 1e-4f })
        assertEquals(1f, startAt45.last().first, 1e-5f)
        assertEquals(1f, startAt45.last().second.alpha, 1e-5f)
    }


    @Test fun u31_kuwoAndNeteaseShareExactHeroTimeline() {
        // R3-FIX14：洛雪与网易云只允许通过同一份 sharedPlaylistHeroSpec + 同一条 Hero 曲线转场，
        // 不再存在洛雪专属 opaqueFirstFrame / integratedCover 分支。
        val origin = PlaylistOrigin(
            playlistId = "lx:1",
            cardRect = Rect(205f, 318f, 380f, 497f),
            coverRect = Rect(205f, 318f, 380f, 497f),
            coverUrl = "cover.jpg",
            recordedAt = 123L,
        )
        val kuwo = sharedPlaylistHeroSpec("lx:1", origin, "cover.jpg")
        val netease = sharedPlaylistHeroSpec("ncm:1", origin, "cover.jpg")
        assertEquals(kuwo.copy(playlistId = "ncm:1"), netease)
        assertEquals(Rect(205f, 318f, 380f, 497f), kuwo.coverRect)

        // 整页 alpha 与网易云一致：p=0 透明由飞行封面接住源卡；p=.55 完全显现；p=1 完整。
        assertEquals(0f, heroPageAlpha(0f), 1e-6f)
        assertEquals(1f, heroPageAlpha(HERO_PAGE_ALPHA_SPAN), 1e-5f)
        assertEquals(1f, heroPageAlpha(1f), 1e-6f)
        assertEquals(0f, heroChromeAlpha(0f), 1e-6f)
        assertEquals(0f, heroRowAlpha(0f, 0), 1e-6f)
        // 飞行封面 p=0 从源卡完整出发，p .86 时页头封面仍未出现，二者在 .86..1 严格守恒交接。
        assertEquals(1f, heroFlyingCoverAlpha(0f), 1e-6f)
        assertEquals(0f, heroHeaderCoverAlpha(0.86f), 1e-6f)
        assertEquals(1f, heroFlyingCoverAlpha(0.86f), 1e-6f)
        assertEquals(1f, heroHeaderCoverAlpha(1f), 1e-6f)
        assertEquals(0f, heroFlyingCoverAlpha(1f), 1e-6f)
        for (i in 0..100) {
            val p = 0.86f + 0.14f * i / 100f
            assertEquals(1f, heroHeaderCoverAlpha(p) + heroFlyingCoverAlpha(p), 1e-4f)
        }
        // 整页/飞行/页头 alpha 全程连续且单调，无硬切、无回退。
        var prevPage = heroPageAlpha(0f)
        for (i in 1..100) {
            val p = i / 100f
            val a = heroPageAlpha(p)
            assertTrue(a >= prevPage - 1e-6f)
            assertTrue(a - prevPage <= .12f)
            prevPage = a
        }
    }

    @Test fun u32_idleHomeAnimationBudgetBounded() {
        // R3-FIX13：首页常驻动画不得按 185Hz 逐帧空转；播放中降到 30fps，暂停/后台为 0 次唤醒。
        val window = 120_000L
        val vsync = IdleCpuBudget.vsyncTicksInWindow(window, 185)
        val throttled = IdleCpuBudget.throttledTicksInWindow(window, IdleCpuBudget.HOME_ANIM_FRAME_MS)
        assertEquals(22_200, vsync)
        assertEquals(3_636, throttled)
        assertTrue(vsync >= throttled * 6)
        assertEquals(0, IdleCpuBudget.activeTicksInWindow(window, IdleCpuBudget.HOME_ANIM_FRAME_MS, active = false))
        assertEquals(throttled, IdleCpuBudget.activeTicksInWindow(window, IdleCpuBudget.HOME_ANIM_FRAME_MS, active = true))
        assertEquals(33L, IdleCpuBudget.HOME_ANIM_FRAME_MS)
        assertEquals(33L, IdleCpuBudget.MINI_LYRIC_CLOCK_MS)
        assertEquals(33L, IdleCpuBudget.EQUALIZER_FRAME_MS)
        assertTrue(IdleCpuBudget.COMPOSER_ENRICH_BATCH <= 8)
        assertTrue(IdleCpuBudget.COMPOSER_ENRICH_IDLE_DELAY_MS >= 30_000L)
    }

    @Test fun u33_ambientThemeBackgroundBudgetBounded() {
        // R3-FIX14：主界面主题/动漫背景不得按 185Hz 重画整屏层树与粒子；环境模式封顶 30fps，
        // 静态主题 0 时钟，暂停/后台 0 唤醒。旧代码仅主题时钟 + 粒子时钟两路就达 370 次/秒。
        val window = 30_000L
        assertEquals(33L, IdleCpuBudget.AMBIENT_FRAME_MS)
        assertEquals(2, IdleCpuBudget.AMBIENT_BACKGROUND_STREAMS)
        val oldOneStream = IdleCpuBudget.vsyncTicksInWindow(window, 185)
        val newOneStream = IdleCpuBudget.throttledTicksInWindow(window, IdleCpuBudget.AMBIENT_FRAME_MS)
        assertEquals(5_550, oldOneStream)
        assertEquals(909, newOneStream)
        assertTrue(oldOneStream >= newOneStream * 6)
        val oldThemeWithAnime = oldOneStream * IdleCpuBudget.AMBIENT_BACKGROUND_STREAMS
        val newWorstMixed = newOneStream * IdleCpuBudget.AMBIENT_BACKGROUND_STREAMS
        assertEquals(11_100, oldThemeWithAnime)
        assertEquals(1_818, newWorstMixed)
        assertTrue(oldThemeWithAnime >= newWorstMixed * 6)
        // 星夜主题只有动漫场景时钟（画布层时钟被层过滤关闭），实测预算 1 路 = 909/30s。
        assertEquals(909, IdleCpuBudget.activeTicksInWindow(window, IdleCpuBudget.AMBIENT_FRAME_MS, active = true))
        assertEquals(0, IdleCpuBudget.activeTicksInWindow(window, IdleCpuBudget.AMBIENT_FRAME_MS, active = false))
    }


    @Test fun u34_heroCoverSingleInstanceBinaryHandoff() {
        // R3-FIX15：Hero 转场全程只允许一个封面实例：飞行封面与页头真实封面严格二值 0/1，任何 p 不得同时可见；
        // 0.9995 时飞行封面恰好停在页头最终矩形（travel 已在 .86 锁满）后整块换手。
        var prevFly = heroFlyingCoverAlpha(0f)
        for (i in 0..10000) {
            val p = i / 10000f
            val fly = heroFlyingCoverAlpha(p)
            val head = heroHeaderCoverAlpha(p)
            assertTrue(fly == 0f || fly == 1f)
            assertTrue(head == 0f || head == 1f)
            assertTrue(fly + head == 1f)
            assertTrue(!(fly > 0f && head > 0f))
            assertTrue(fly <= prevFly + 1e-6f)
            prevFly = fly
        }
        assertEquals(1f, heroFlyingCoverAlpha(0.9994f), 0f)
        assertEquals(0f, heroHeaderCoverAlpha(0.9994f), 0f)
        assertEquals(0f, heroFlyingCoverAlpha(0.9995f), 0f)
        assertEquals(1f, heroHeaderCoverAlpha(0.9995f), 0f)
        assertEquals(0f, heroHandoff(.9f), 0f)
        assertEquals(1f, heroHandoff(.9995f), 0f)
    }

    @Test fun u35_heroBackdropAndContentAreLayeredWithoutGhost() {
        // R3-FIX16：Hero 页底玻璃背景由 PlaylistHeroHost 独立层按 heroPageBackdropAlpha 快速铺满，
        // 内容层按 heroPageAlpha(.55) 慢淡入；背景层先不透明，源网格/文字不会透过半透明整页形成重影。
        assertTrue(heroPageBackdropAlpha(.075f) > .9f)
        assertTrue(heroPageAlpha(.075f) < .06f)
        for (i in 0..1000) {
            val p = i / 1000f
            assertTrue(heroPageBackdropAlpha(p) >= heroPageAlpha(p) - 1e-6f)
            assertTrue(heroPageBackdropAlpha(p) in 0f..1f)
            assertTrue(heroPageAlpha(p) in 0f..1f)
        }
        // 源/页头封面二值单实例不受分层影响。
        assertEquals(1f, heroFlyingCoverAlpha(0f), 0f)
        assertEquals(0f, heroHeaderCoverAlpha(0f), 0f)
        assertEquals(0f, heroFlyingCoverAlpha(1f), 0f)
        assertEquals(1f, heroHeaderCoverAlpha(1f), 0f)
    }
}
