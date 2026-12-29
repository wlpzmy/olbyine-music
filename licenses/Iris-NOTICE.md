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
## R3 大版本 Iris 全面动效（2026-12-29，Modified for Olbyine）

- 上游 commit：`6eecaf8bdd7280ece47381d2567bba535feff734`（Apache-2.0，全文见 `licenses/Iris-Apache-2.0.txt`）
- modified-files：
  - `app/src/main/kotlin/com/olbyine/music/ui/motion/Overscroll.kt` — R3 删除分层 field，恢复单层整页回弹，补边缘 tick 回调与 `PULL_GAIN_SCALE`。
  - `app/src/main/kotlin/com/olbyine/music/ui/motion/Fling.kt` — 新增，单文件移植 ColorOS Iris Fling（摩擦/距离/时长系数、`FlingPlan`、`IrisFlingBehavior`）。
  - `app/src/main/kotlin/com/olbyine/music/ui/motion/TouchMotion.kt` — 新增，单文件移植 TouchMotion（按压/释放/拖动跟随与橡皮筋形变），加 reduce-motion 守卫。
  - `app/src/main/kotlin/com/olbyine/music/ui/motion/IrisIndication.kt` — 新增/合并，按压高亮 300ms/210ms、深 20%/浅 12%。
  - `app/src/main/kotlin/com/olbyine/music/ui/motion/Glow.kt` — 新增，仅 `touchGlow`（0.135 / 140dp），无 persistentGlow/softShadow。
  - `app/src/main/kotlin/com/olbyine/music/ui/motion/IrisMotionTokens.kt` — 新增，页面/弹层/遮罩/触摸常量与 `IrisSwitches`。
  - `app/src/main/kotlin/com/olbyine/music/ui/motion/ExposeColor.kt` — 自研封面露色取色（不声称 Iris 源码）。
  - `app/src/main/kotlin/com/olbyine/music/ui/motion/PlaylistHeroMath.kt` / `PlaylistHeroHost.kt` — 自研歌单共享元素数学与宿主（不声称 Iris 源码）。
  - `app/src/main/kotlin/com/olbyine/music/ui/motion/CoverHandoff.kt` — 自研重写（白名单记录、默认 null）。
