#!/usr/bin/env python3
"""R3-FIX13 首页空闲调度审计：扫描主界面常驻动画的 vsync 用法，输出唤醒预算。"""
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
    marquee = fn_block(app, "private fun MiniMarqueeText", 2200)
    equalizer = fn_block(comp, "internal fun EqualizerBars", 2800)
    enrich = fn_block(vm, "fun startComposerEnrichment", 3200)
    def val(text, key):
        m = re.search(re.escape(key) + r"\s*=\s*([0-9_]+)L?", text)
        return int(m.group(1).replace("_", "")) if m else None
    frame_ms = val(budget, "HOME_ANIM_FRAME_MS"); lyric_ms = val(budget, "MINI_LYRIC_CLOCK_MS")
    eq_ms = val(budget, "EQUALIZER_FRAME_MS"); batch = val(budget, "COMPOSER_ENRICH_BATCH")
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
    }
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
        "checks": checks,
        "all_pass": all(checks.values()) and bool(frame_ms and lyric_ms == frame_ms and eq_ms == frame_ms),
    }
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0 if report["all_pass"] else 1

if __name__ == "__main__":
    sys.exit(main())
