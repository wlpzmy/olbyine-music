# Iris overscroll（ColorOS-17-Jetpack-Compose）

- Upstream: https://github.com/Markus-Q/ColorOS-17-Jetpack-Compose
- Commit: 6eecaf8bdd7280ece47381d2567bba535feff734
- File: iris-effects/src/main/kotlin/dev/irisui/effects/Overscroll.kt（399 行）
- License: Apache-2.0（全文见 licenses/Iris-Apache-2.0.txt）
- Copyright: 2026 Markus-Q（上游仓库作者与贡献者；文件头为本项目移植时补写）
- 本项目落点: app/src/main/kotlin/com/olbyine/music/ui/motion/Overscroll.kt
- 修改说明（2026-12-28，Olbyine）:
  1. 包名 dev.irisui.effects → com.olbyine.music.ui.motion；
  2. 移除 ColorOS 触感耦合（LocalColorOSHaptics / IrisHaptic.Edge / tick() / TickSpeed / TickOffsetDp / host）；
  3. 增加仅调试可见的 MotionTelemetry 采样调用（不改运动行为）；
  4. 弹簧常数、增益公式、软限幅与手势逻辑未改。