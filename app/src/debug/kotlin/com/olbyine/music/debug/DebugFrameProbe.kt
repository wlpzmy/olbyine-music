package com.olbyine.music.debug

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.Window
import com.olbyine.music.ui.motion.MotionTelemetry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.ceil

/**
 * P0 只读诊断探针：只存在于 debug 源集（app/src/debug），release 构建不含本类。
 *
 * 用法（adb）：
 *   am broadcast -a com.olbyine.music.DEBUG_FRAME_PROBE --es action start --es scenario press_open_sheet
 *   am broadcast -a com.olbyine.music.DEBUG_FRAME_PROBE --es action stop --es out /sdcard/Android/data/com.olbyine.music/files/frameprobe.json
 *   am broadcast -a com.olbyine.music.DEBUG_FRAME_PROBE --es action dump [--es out <path>]
 *
 * 数据来源：Window.addOnFrameMetricsAvailableListener（FrameMetrics.TOTAL_DURATION）+ Choreographer 采样刷新率。
 * 说明：本 SDK 的 FrameMetrics 没有 EXPECTED_DURATION / CPU_DURATION 常量，所以
 *   - 预算帧长 expectedNs = 1e9 / display.refreshRate（当前刷新率下的一帧时长）
 *   - overrunMs = (TOTAL_DURATION - expectedNs) / 1e6（> 0 记 overBudget）
 *   - cpuMs 取 TOTAL_DURATION / 1e6（FrameMetrics.TOTAL_DURATION 就是 app 侧该帧总耗时）
 *   - intervalMs 取相邻两次帧回调的间隔
 *   - droppedVsync = overrun 超过一整帧预算的帧数（丢了一帧 vsync 截止期）
 * slowUi / slowDraw 由测试岗用 dumpsys gfxinfo framestats 直接读，这里输出 null 占位保证字段齐全。
 */
class DebugFrameProbe : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.getStringExtra("action") ?: "dump"
        val scenario = intent.getStringExtra("scenario")
        val out = intent.getStringExtra("out")
        when (action) {
            "start" -> FrameProbeState.start(context, scenario)
            "stop" -> FrameProbeState.stop(context, out, scenario)
            "dump" -> FrameProbeState.dump(context, out, scenario)
            else -> Log.w(FrameProbeState.TAG, "unknown action=$action")
        }
    }

    /** debug 清单里的 ContentProvider：进程一启动就注册 Activity 回调，保证 start 广播到的时候能拿到前台窗口。 */
    class Init : ContentProvider() {
        override fun onCreate(): Boolean {
            val app = context?.applicationContext as? Application ?: return false
            FrameProbeState.ensureRegistered(app)
            return true
        }

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
}

/** 每流采样上限（R0）：超出置 truncated 并停止追加。 */
private const val MOTION_LIMIT = 200_000

private object FrameProbeState {
    const val TAG = "DebugFrameProbe"

    private var app: Application? = null
    private var activity: Activity? = null
    private var thread: HandlerThread? = null
    private var window: Window? = null
    private var listener: Window.OnFrameMetricsAvailableListener? = null
    private var choreographer: Choreographer? = null
    private var frameCallback: Choreographer.FrameCallback? = null

    private var running = false
    private var scenario = ""
    private var startUptime = 0L
    private var lastFrameNs = 0L
    private var firstFrameDelayMs = -1.0

    private val totals = ArrayList<Long>()
    private val intervals = ArrayList<Long>()
    private val overruns = ArrayList<Long>()
    private var overBudget = 0
    private var droppedVsync = 0

    private val refreshChanges = JSONArray()
    private var lastRefreshRate = -1f
    private var lastPreferredRate = -1f

    // R0/R1：MotionTelemetry 采样落盘（每流上限 200,000 条；超限置 truncated 并停止追加；settles 无上限）。
    private val sheetStream = MotionStream(MOTION_LIMIT)
    private val pageStream = MotionStream(MOTION_LIMIT)
    private val overscrollStream = MotionStream(MOTION_LIMIT)
    private val settleStream = MotionStream(Int.MAX_VALUE)
    // S/M：新增遥测流（sheetVisual / anchors / events / handoff / layers / backdrop / contentBounce / overdrag / dismiss / press）。
    private val sheetVisualStream = MotionStream(MOTION_LIMIT)
    private val frameAnchorStream = MotionStream(MOTION_LIMIT)
    private val coverOverlayStream = MotionStream(MOTION_LIMIT)
    private val coverPageStream = MotionStream(MOTION_LIMIT)
    private val contentBounceStream = MotionStream(MOTION_LIMIT)
    private val overdragStream = MotionStream(MOTION_LIMIT)
    private val dismissStream = MotionStream(MOTION_LIMIT)
    private val anchorRows = JSONArray()
    private val eventRows = JSONArray()
    private val layerRows = JSONArray()
    private val backdropRows = JSONArray()
    private val backdropDeltaRows = JSONArray()
    private val pressRows = JSONArray()
    private var lastBackdropRecords = 0
    private var durationMs = 0L

    private fun jcopy(src: JSONArray): JSONArray = synchronized(src) { JSONArray(src.toString()) }

    private val motionSink = object : MotionTelemetry.Sink {
        override fun onSheet(value: Float, travelPx: Float, tNs: Long) {
            sheetStream.add(tNs, value, travelPx)
        }

        override fun onPage(progress: Float, travelPx: Float, tNs: Long) {
            pageStream.add(tNs, progress, travelPx)
        }

        override fun onOverscroll(x: Float, y: Float, touching: Boolean, density: Float, tNs: Long) {
            overscrollStream.add(tNs, x, y, if (touching) 1f else 0f, density)
        }

        override fun onSettle(to: Float, velocity: Float, stiffness: Float, dampingRatio: Float) {
            settleStream.add(0L, to, velocity, stiffness, dampingRatio)
        }

        override fun onSheetVisual(pVis: Float, alpha: Float, tNs: Long) {
            sheetVisualStream.add(tNs, pVis, alpha)
        }

        override fun onAnchor(key: String, l: Float, t: Float, r: Float, b: Float, tNs: Long) {
            synchronized(anchorRows) {
                if (anchorRows.length() < MOTION_LIMIT) anchorRows.put(JSONArray().put(tNs).put(key).put(l.toDouble()).put(t.toDouble()).put(r.toDouble()).put(b.toDouble()))
            }
        }

        override fun onFrameAnchor(key: String, l: Float, t: Float, r: Float, b: Float, tNs: Long) {
            frameAnchorStream.add(tNs, l, t, r, b)
        }

        override fun onEvent(name: String, tNs: Long) {
            synchronized(eventRows) {
                if (eventRows.length() < MOTION_LIMIT) eventRows.put(JSONArray().put(tNs).put(name))
            }
        }

        override fun onCoverOverlay(alpha: Float, tNs: Long) {
            coverOverlayStream.add(tNs, alpha, 0f)
        }

        override fun onCoverPage(alpha: Float, tNs: Long) {
            coverPageStream.add(tNs, alpha, 0f)
        }

        override fun onLayer(tag: String, translationY: Float, tNs: Long) {
            synchronized(layerRows) {
                if (layerRows.length() < MOTION_LIMIT) layerRows.put(JSONArray().put(tNs).put(tag).put(translationY.toDouble()))
            }
        }

        override fun onBackdrop(tag: String, records: Int) {
            val delta = records - lastBackdropRecords
            lastBackdropRecords = records
            synchronized(backdropRows) {
                if (backdropRows.length() < MOTION_LIMIT) backdropRows.put(JSONArray().put(tag).put(records))
            }
            synchronized(backdropDeltaRows) {
                if (backdropDeltaRows.length() < MOTION_LIMIT) backdropDeltaRows.put(JSONArray().put(tag).put(delta))
            }
        }

        override fun onContentBounce(headerPx: Float, row0Px: Float, containerPx: Float, tNs: Long) {
            contentBounceStream.add(tNs, headerPx, row0Px, containerPx)
        }

        override fun onOverdrag(contentPx: Float, artworkPx: Float, bgPx: Float, tNs: Long) {
            overdragStream.add(tNs, contentPx, artworkPx, bgPx)
        }

        override fun onDismiss(close: Boolean, value: Float, velocity: Float, draggedPx: Float, tNs: Long) {
            dismissStream.add(tNs, if (close) 1f else 0f, value, velocity, draggedPx)
        }

        override fun onPress(key: String, tNs: Long) {
            synchronized(pressRows) {
                if (pressRows.length() < MOTION_LIMIT) pressRows.put(JSONArray().put(tNs).put(key))
            }
        }
    }

    fun ensureRegistered(app: Application) {
        if (this.app === app) return
        this.app = app
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityResumed(a: Activity) {
                activity = a
                if (running && window !== a.window) attach(a)
            }
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {
                if (activity === a) {
                    detach()
                    activity = null
                }
            }
        })
    }

    fun start(context: Context, scenarioName: String?) {
        (context.applicationContext as? Application)?.let { ensureRegistered(it) }
        detach()
        synchronized(this) {
            totals.clear()
            intervals.clear()
            overruns.clear()
            overBudget = 0
            droppedVsync = 0
            refreshChanges.length()
            lastRefreshRate = -1f
            lastPreferredRate = -1f
            lastFrameNs = 0L
            firstFrameDelayMs = -1.0
            sheetStream.clear()
            pageStream.clear()
            overscrollStream.clear()
            settleStream.clear()
            durationMs = 0L
            scenario = scenarioName ?: ""
            startUptime = SystemClock.uptimeMillis()
            running = true
            MotionTelemetry.sink = motionSink
            MotionTelemetry.enabled = true
        }
        val a = activity
        if (a != null) attach(a) else Log.w(TAG, "start: no resumed activity, will attach when resumed")
        Log.i(TAG, "start scenario=${scenarioName ?: ""}")
    }

    fun stop(context: Context, out: String?, scenarioName: String?) {
        if (!running) Log.w(TAG, "stop: not running")
        MotionTelemetry.enabled = false
        synchronized(this) {
            if (running) durationMs = SystemClock.uptimeMillis() - startUptime
        }
        val json = buildJson(scenarioName).toString()
        writeOut(context, out, json)
        running = false
        detach()
    }

    fun dump(context: Context, out: String?, scenarioName: String?) {
        writeOut(context, out, buildJson(scenarioName).toString())
    }

    private fun attach(a: Activity) {
        detach()
        val win = a.window ?: return
        val t = HandlerThread("DebugFrameProbe").also { it.start() }
        val h = Handler(t.looper)
        val l = Window.OnFrameMetricsAvailableListener { _, metrics, _ -> onFrame(metrics) }
        win.addOnFrameMetricsAvailableListener(l, h)
        thread = t
        window = win
        listener = l

        val ch = Choreographer.getInstance()
        val cb = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!running) return
                sampleRefreshRates()
                ch.postFrameCallback(this)
            }
        }
        ch.postFrameCallback(cb)
        choreographer = ch
        frameCallback = cb
        lastRefreshRate = -1f
        lastPreferredRate = -1f
    }

    private fun detach() {
        val w = window
        val l = listener
        if (w != null && l != null) runCatching { w.removeOnFrameMetricsAvailableListener(l) }
        frameCallback?.let { cb -> runCatching { choreographer?.removeFrameCallback(cb) } }
        thread?.quitSafely()
        thread = null
        window = null
        listener = null
        choreographer = null
        frameCallback = null
    }

    private fun displayRate(): Float {
        val a = activity ?: return 0f
        return try {
            @Suppress("DEPRECATION")
            a.windowManager.defaultDisplay.refreshRate
        } catch (_: Throwable) {
            0f
        }
    }

    private fun onFrame(m: FrameMetrics) {
        if (!running) return
        val total = m.getMetric(FrameMetrics.TOTAL_DURATION)
        val nowNs = System.nanoTime()
        val rate = displayRate()
        val budgetNs = if (rate > 1f) (1_000_000_000.0 / rate).toLong() else 0L
        val over = if (budgetNs > 0L) total - budgetNs else 0L
        synchronized(this) {
            totals.add(total)
            if (lastFrameNs != 0L) intervals.add((nowNs - lastFrameNs).coerceAtLeast(0L))
            lastFrameNs = nowNs
            overruns.add(over)
            if (over > 0L) overBudget++
            if (budgetNs > 0L && over > budgetNs) droppedVsync++
            if (firstFrameDelayMs < 0.0) firstFrameDelayMs = (SystemClock.uptimeMillis() - startUptime).toDouble()
        }
    }

    private fun sampleRefreshRates() {
        val a = activity ?: return
        val rate = displayRate()
        val preferred = try {
            a.window?.attributes?.preferredRefreshRate ?: 0f
        } catch (_: Throwable) {
            0f
        }
        val t = SystemClock.uptimeMillis() - startUptime
        synchronized(this) {
            if (lastRefreshRate < 0f) lastRefreshRate = rate
            if (lastPreferredRate < 0f) lastPreferredRate = preferred
            if (rate != lastRefreshRate) {
                refreshChanges.put(JSONObject().put("tMs", t).put("from", round3(lastRefreshRate.toDouble())).put("to", round3(rate.toDouble())))
                lastRefreshRate = rate
            }
            if (preferred != lastPreferredRate) {
                refreshChanges.put(JSONObject().put("tMs", t).put("from", round3(lastPreferredRate.toDouble())).put("to", round3(preferred.toDouble())).put("preferred", true))
                lastPreferredRate = preferred
            }
        }
    }

    private fun buildJson(scenarioOverride: String?): JSONObject = synchronized(this) {
        val totalsSorted = totals.toLongArray().also { it.sort() }
        val intervalsSorted = intervals.toLongArray().also { it.sort() }
        val overrunsSorted = overruns.toLongArray().also { it.sort() }
        val frames = totals.size
        val o = JSONObject()
        o.put("scenario", if (!scenarioOverride.isNullOrEmpty()) scenarioOverride else scenario)
        o.put("frames", frames)
        o.put("intervalMs", pctObject(intervalsSorted, listOf(0.5, 0.9, 0.99)))
        o.put("cpuMs", pctObject(totalsSorted, listOf(0.5, 0.9, 0.99)))
        val over = JSONObject()
        if (overrunsSorted.isEmpty()) {
            over.put("p90", JSONObject.NULL)
            over.put("p99", JSONObject.NULL)
            over.put("max", JSONObject.NULL)
        } else {
            over.put("p90", ms(percentile(overrunsSorted, 0.90)))
            over.put("p99", ms(percentile(overrunsSorted, 0.99)))
            over.put("max", ms(overrunsSorted.last().toDouble()))
        }
        o.put("overrunMs", over)
        o.put("overBudgetFrames", overBudget)
        o.put("overBudgetRatio", if (frames > 0) round3(overBudget.toDouble() / frames) else 0.0)
        o.put("droppedVsync", droppedVsync)
        o.put("refreshRateChanges", refreshChanges)
        o.put("firstFrameDelayMs", if (firstFrameDelayMs < 0) JSONObject.NULL else round3(firstFrameDelayMs))
        o.put("slowUi", JSONObject.NULL)
        o.put("slowDraw", JSONObject.NULL)
        o.put("durationMs", if (running) SystemClock.uptimeMillis() - startUptime else durationMs)
        val sheetSnap = sheetStream.snapshot()
        val pageSnap = pageStream.snapshot()
        val overscrollSnap = overscrollStream.snapshot()
        val settleSnap = settleStream.snapshot()
        val motion = JSONObject()
        motion.put("sheet", sheetSnap.pairJson())
        motion.put("page", pageSnap.pairJson())
        motion.put("overscroll", overscrollSnap.overscrollJson())
        motion.put("settles", settleSnap.settleJson())
        val sheetVisualSnap = sheetVisualStream.snapshot()
        val frameAnchorSnap = frameAnchorStream.snapshot()
        val coverOverlaySnap = coverOverlayStream.snapshot()
        val coverPageSnap = coverPageStream.snapshot()
        val contentBounceSnap = contentBounceStream.snapshot()
        val overdragSnap = overdragStream.snapshot()
        val dismissSnap = dismissStream.snapshot()
        motion.put("sheetVisual", sheetVisualSnap.pairJson())
        motion.put("frameAnchors", frameAnchorSnap.pairJson())
        motion.put("anchors", jcopy(anchorRows))
        motion.put("events", jcopy(eventRows))
        motion.put("handoff", JSONObject().put("overlay", coverOverlaySnap.pairJson()).put("page", coverPageSnap.pairJson()))
        motion.put("layers", jcopy(layerRows))
        motion.put("backdrop", jcopy(backdropRows))
        motion.put("backdropDelta", jcopy(backdropDeltaRows))
        motion.put("contentBounce", contentBounceSnap.pairJson())
        motion.put("overdrag", overdragSnap.pairJson())
        motion.put("dismiss", dismissSnap.pairJson())
        motion.put("press", jcopy(pressRows))
        motion.put("truncated", sheetSnap.truncated || pageSnap.truncated || overscrollSnap.truncated || sheetVisualSnap.truncated)
        o.put("motion", motion)
        o
    }

    private fun writeOut(context: Context, out: String?, json: String) {
        val candidates = ArrayList<String>()
        if (!out.isNullOrBlank()) candidates.add(out)
        context.getExternalFilesDir(null)?.let { candidates.add(File(it, "frameprobe.json").absolutePath) }
        candidates.add(File(context.filesDir, "frameprobe.json").absolutePath)
        for (p in candidates) {
            val f = File(p)
            val ok = runCatching {
                f.parentFile?.mkdirs()
                f.writeText(json)
            }.isSuccess
            if (ok) {
                Log.i(TAG, "frameprobe written: ${f.absolutePath} (${json.length} chars)")
                logJson(json)
                return
            }
        }
        Log.e(TAG, "frameprobe write failed")
        logJson(json)
    }

    private fun logJson(json: String) {
        val chunk = 3000
        var i = 0
        while (i < json.length) {
            Log.i(TAG, json.substring(i, minOf(i + chunk, json.length)))
            i += chunk
        }
    }

    private fun round3(v: Double): Double = Math.round(v * 1000.0) / 1000.0

    private fun percentile(sorted: LongArray, p: Double): Double {
        if (sorted.isEmpty()) return Double.NaN
        val idx = (ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)
        return sorted[idx].toDouble()
    }

    private fun ms(v: Double): Double = round3(v / 1_000_000.0)

    private fun pctObject(sortedNs: LongArray, ps: List<Double>): JSONObject {
        val o = JSONObject()
        for (p in ps) {
            val name = "p" + (p * 100).toInt()
            if (sortedNs.isEmpty()) o.put(name, JSONObject.NULL) else o.put(name, ms(percentile(sortedNs, p)))
        }
        return o
    }
}
/**
 * 定长上限的采样缓冲（R0）：tNs + 最多 4 个 float 字段；超限置 [truncated] 并停止追加。
 * add 可能在主线程绘制/手势回调里调用，buildJson 在广播线程读，故所有访问加锁。
 */
private class MotionStream(private val limit: Int) {
    private var size = 0
    private var t = LongArray(256)
    private var a = FloatArray(256)
    private var b = FloatArray(256)
    private var c = FloatArray(256)
    private var d = FloatArray(256)

    var truncated = false
        private set

    @Synchronized
    fun add(tNs: Long, v1: Float, v2: Float, v3: Float = 0f, v4: Float = 0f) {
        if (size >= limit) {
            truncated = true
            return
        }
        if (size == t.size) {
            val n = t.size * 2
            t = t.copyOf(n)
            a = a.copyOf(n)
            b = b.copyOf(n)
            c = c.copyOf(n)
            d = d.copyOf(n)
        }
        t[size] = tNs
        a[size] = v1
        b[size] = v2
        c[size] = v3
        d[size] = v4
        size++
    }

    @Synchronized
    fun clear() {
        size = 0
        truncated = false
    }

    @Synchronized
    fun snapshot(): MotionStream {
        val copy = MotionStream(limit)
        copy.size = size
        copy.t = t.copyOf(size)
        copy.a = a.copyOf(size)
        copy.b = b.copyOf(size)
        copy.c = c.copyOf(size)
        copy.d = d.copyOf(size)
        copy.truncated = truncated
        return copy
    }

    /** [[tNs, value, travelPx], ...]（sheet / page）。 */
    fun pairJson(): JSONArray {
        val out = JSONArray()
        for (i in 0 until size) {
            out.put(JSONArray().put(t[i]).put(a[i].toDouble()).put(b[i].toDouble()))
        }
        return out
    }

    /** [[tNs, xPx, yPx, touchingBool, density], ...]（overscroll）。 */
    fun overscrollJson(): JSONArray {
        val out = JSONArray()
        for (i in 0 until size) {
            out.put(JSONArray().put(t[i]).put(a[i].toDouble()).put(b[i].toDouble()).put(c[i] != 0f).put(d[i].toDouble()))
        }
        return out
    }

    /** [[to, velocity, stiffness, dampingRatio], ...]（settles，无时间戳）。 */
    fun settleJson(): JSONArray {
        val out = JSONArray()
        for (i in 0 until size) {
            out.put(JSONArray().put(a[i].toDouble()).put(b[i].toDouble()).put(c[i].toDouble()).put(d[i].toDouble()))
        }
        return out
    }
}
