# 原生重写分工与宽屏计划

本文件给接手的会话（Claude 或 Codex）用：先读这里，再读 [PARITY.md](PARITY.md)。每个模块独立完成、独立提交，改动只碰“负责文件”一栏，避免互相覆盖。

## 约定

- Kotlin + Jetpack Compose + Material 3，沿用现有结构：路由是 `MainActivity.kt` 里 `App()` 的字符串栈，页面拿 `open: Open` 和 `back`。
- 宽屏统一用 `Adaptive.kt`：
  - `rememberWindowLayout()` 给出 `WidthClass`（COMPACT < 600dp、MEDIUM < 840dp、EXPANDED ≥ 840dp）。
  - `layout.rail`：非紧凑窗口用侧边导航栏。
  - `layout.twoPane`：EXPANDED，或 MEDIUM 横屏时，主次两栏并排。
  - `TwoPane(layout, primary, secondary)`：宽时左右分栏，窄时上下堆叠。
  - `ContentWidth { }`：单列文字页面居中并限宽 720dp。
- 不新增依赖（当前环境无法从 Google Maven 拉新构件验证）。
- 紧凑窗口（Robolectric 默认 320×470dp、测试里的 411×850dp）下的布局和文字保持不变，现有测试按文字找节点。
- 中文界面文案，不引入原版没有的功能。

## 模块与状态

|模块|内容|负责文件|状态|
|---|---|---|---|
|W0 宽屏基础|窗口尺寸分级、侧边导航栏、两栏与限宽组件|`Adaptive.kt`、`MainActivity.kt` 的 `App()`|完成（2026-12-14）|
|W1 视频页|宽屏左播放器右简介/评论/相关；本地播放器；剧集详情两栏|`Player.kt`（`Video`、`LocalPlayer`、`Comments`）、`Season.kt`|进行中|
|W2 直播间|宽屏左播放器右近期弹幕与房间信息；直播首页分区|`Live.kt`|进行中|
|W3 列表与设置页|消息中心列表-详情两栏；我的、设置、账号、关注、本机与在线收藏、离线缓存、登录页限宽或两栏|`Messages.kt`、`Personal.kt`、`Online.kt`、`Social.kt`、`Login.kt`、`OfflineShelf.kt`|进行中|
|W4 首页与搜索|首页顶栏在宽屏的排布；搜索页宽屏左历史热搜、右结果|`MainActivity.kt` 的 `Home`/`Hot`、`Discovery.kt`|待做|
|F 功能补齐|按 PARITY.md 的“待做”逐项移植（专栏、动态详情、评论交互、弹幕屏蔽、设置项等）|按页面新建文件|待做|

更新本表时只改自己模块那一行。

## 验证

本地需要 JDK 21、Android SDK 35：

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

宽屏改动另需在平板或可折叠设备、手机横屏和分屏下各看一次，确认旋转后状态不丢、返回键行为不变。
