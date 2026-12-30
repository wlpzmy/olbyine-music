#!/usr/bin/env python3
"""R3-FIX13/R3-FIX14 首页空闲调度审计：扫描主界面常驻动画的 vsync 用法，输出唤醒预算。"""
import json, os, re, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
UI = os.path.join(ROOT, "app/src/main/kotlin/com/olbyine/music/ui")
VM = os.path.join(ROOT, "app/src/main/kotlin/com/olbyine/music/MainViewModel.kt")

def read(p):
    with open(p, encoding="utf-8") as f: return f.read()

def fn_block(text, name, span=2600):
    i = text.find(name)
    return text[i:i+span] if i >= 0 else ""

def main():
    app = read(os.path.join(UI, "OlbyineApp.kt"))
    comp = read(os.path.join(UI, "Components.kt"))
    plp = read(os.path.join(UI, "PlayerLyricPreview.kt"))
    vm = read(VM)
    budget = read(os.path.join(UI, "motion/IdleCpuBudget.kt"))
    dg = read(os.path.join(UI, "DesignGallery.kt"))
    ldr = read(os.path.join(UI, "LockDesignRender.kt"))
    anime = read(os.path.join(UI, "AnimeBackdrop.kt"))
    marquee = fn_block(app, "private fun MiniMarqueeText", 2200)
    equalizer = fn_block(comp, "internal fun EqualizerBars", 2800)
    enrich = fn_block(vm, "fun startComposerEnrichment", 3200)
    def val(text, key):
        m = re.search(re.escape(key) + r"\s*=\s*([0-9_]+)L?", text)
        return int(m.group(1).replace("_", "")) if m else None
    frame_ms = val(budget, "HOME_ANIM_FRAME_MS"); lyric_ms = val(budget, "MINI_LYRIC_CLOCK_MS")
    eq_ms = val(budget, "EQUALIZER_FRAME_MS"); batch = val(budget, "COMPOSER_ENRICH_BATCH")
    ambient_ms = val(budget, "AMBIENT_FRAME_MS"); ambient_streams = val(budget, "AMBIENT_BACKGROUND_STREAMS")
    idle_ms = val(budget, "COMPOSER_ENRICH_IDLE_DELAY_MS")
    def ticks(window_ms, interval_ms): return window_ms // interval_ms if interval_ms else 0
    window = 120_000
    checks = {
        "marquee_no_vsync": "withFrameNanos" not in marquee,
        "marquee_playing_gate": "private fun MiniMarqueeText" in app and "playing: Boolean = false" in marquee,
        "equalizer_no_vsync": "withFrameNanos" not in equalizer,
        "equalizer_delay_tick": "EQUALIZER_FRAME_MS" in equalizer and "if (!playing && !moving) break" in equalizer,
        "mini_lyric_throttled": "intervalMs: Long = 0L" in plp and "if (intervalMs > 0L)" in plp and "MINI_LYRIC_CLOCK_MS" in app,
        "composer_batch_capped": "COMPOSER_ENRICH_BATCH" in enrich and "attempted >= budget.COMPOSER_ENRICH_BATCH" in enrich,
        "composer_sleeps_long": "COMPOSER_ENRICH_IDLE_DELAY_MS" in enrich,
        "home_refresh_mode_system": "RefreshMode.SYSTEM -> 0f" in app,
        "ambient_constant_throttled": ambient_ms == 33 and ambient_streams == 2,
        "ambient_local_provided": "LocalAmbientDesign provides true" in dg,
        "ambient_home_anime": "ambient = true," in app and "if (ambient) IdleCpuBudget.AMBIENT_FRAME_MS else 0L" in anime,
        "ambient_anime_lifecycle": "lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED)" in anime,
        "ambient_design_lifecycle": "lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED)" in ldr,
        "ambient_design_no_frame_loop": "if (paused || !enabled) return@LaunchedEffect" in ldr and "delay(IdleCpuBudget.AMBIENT_FRAME_MS)" in ldr,
        "ambient_static_layer_no_clock_read": "val animatedByClock = anim != \"none\" || intro != \"none\" || react != \"none\"" in ldr and "val now = if (animatedByClock) clock.value else 0f" in ldr,
        "ambient_anime_layer_inherits": "ambient = LocalAmbientDesign.current" in ldr,
    }
    def rate(window_ms, interval_ms): return 1000 // interval_ms if interval_ms else 0
    ambient_new_per_s = rate(1000, ambient_ms) if ambient_ms else None
    old_ambient_streams = ambient_streams or 2
    # 旧实现：主题画布时钟无条件 185Hz + 动漫粒子时钟 185Hz（星夜主题两路同时跑）。
    old_ambient_per_s = 185 * old_ambient_streams
    # 新实现：t_starry 仅剩 AnimeBackdrop 一路 30fps（画布时钟因无 anim 层而禁用）；网格渐变仅画布时钟一路 30fps；
    # worst-case 同一设计同时含动漫场景+动画层才有两路。
    new_ambient_single_per_s = ambient_new_per_s
    new_ambient_worst_per_s = (ambient_new_per_s or 0) * old_ambient_streams
    static_per_s = 0
    paused_per_s = 0
    old_vsync_per_s = 185
    streams = ["mini_marquee", "mini_lyric_clock", "equalizer_bars"]
    new_per_s = 1000 // frame_ms if frame_ms else None
    report = {
        "window_s": window // 1000,
        "device_refresh_hz_assumed": old_vsync_per_s,
        "streams": streams,
        "old": {
            "per_stream_wakeups_per_s": old_vsync_per_s,
            "total_wakeups_per_s": old_vsync_per_s * len(streams),
            "total_wakeups_120s": old_vsync_per_s * len(streams) * (window // 1000),
        },
        "new": {
            "frame_ms": frame_ms, "mini_lyric_ms": lyric_ms, "equalizer_ms": eq_ms,
            "per_stream_wakeups_per_s_playing": new_per_s,
            "total_wakeups_per_s_playing": new_per_s * len(streams) if new_per_s else None,
            "total_wakeups_120s_playing": new_per_s * len(streams) * (window // 1000) if new_per_s else None,
            "paused_home_wakeups_per_s": 0,
            "reduction_x_playing": round((old_vsync_per_s * len(streams)) / (new_per_s * len(streams)), 2) if new_per_s else None,
            "jvm_ticks_120s_185hz": 185 * (window // 1000),
            "jvm_ticks_120s_throttled": ticks(window, frame_ms) if frame_ms else None,
            "jvm_ticks_120s_paused": 0,
        },
        "composer_enrich": {
            "batch_max": batch, "idle_delay_ms": idle_ms,
            "max_requests_per_120s": (120_000 // idle_ms + 1) * batch if idle_ms and batch else None,
        },
        "ambient_background": {
            "old_streams": old_ambient_streams,
            "old_wakeups_per_s": old_ambient_per_s,
            "old_wakeups_120s": (ambient_streams or 2) * 185 * (window // 1000),
            "new_frame_ms": ambient_ms,
            "new_per_stream_wakeups_per_s": ambient_new_per_s,
            "new_starry_mesh_wakeups_per_s": new_ambient_single_per_s,
            "new_starry_mesh_wakeups_120s": (window // ambient_ms) if ambient_ms else None,
            "new_mixed_worst_wakeups_per_s": new_ambient_worst_per_s,
            "new_mixed_worst_wakeups_120s": (window // ambient_ms) * old_ambient_streams if ambient_ms else None,
            "new_static_theme_wakeups_per_s": static_per_s,
            "new_paused_or_background_wakeups_per_s": paused_per_s,
            "starry_mesh_reduction_x": round(((ambient_streams or 2) * 185 * (window // 1000)) / (window // ambient_ms), 2) if ambient_ms else None,
            "mixed_worst_reduction_x": round(((ambient_streams or 2) * 185 * (window // 1000)) / ((window // ambient_ms) * old_ambient_streams), 2) if ambient_ms else None,
            "note": "理论调度唤醒预算（按 185Hz 设备计算），不是真机 CPU/功耗实测；星夜主题旧实现两路 185Hz 时钟（画布+动漫），新实现画布时钟因无非动漫动画层禁用，只保留动漫 30fps 一路",
        },
        "checks": checks,
        "all_pass": all(checks.values()) and bool(frame_ms and lyric_ms == frame_ms and eq_ms == frame_ms and ambient_ms == 33 and ambient_streams == 2),
    }
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0 if report["all_pass"] else 1

if __name__ == "__main__":
    sys.exit(main())
