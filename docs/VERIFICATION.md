# Android 阶段验证 · 2026-12-14

[固定上游](https://github.com/bggRGjQaUbCoE/PiliPlus/tree/cc14046fe1af6a1722e3929fa44e835d1a82ef5e) · [逐屏矩阵](PARITY.md) · [原始声明](notices/upstream.md)

## 复测

使用 JDK 21、Gradle Wrapper 8.11.1、Android SDK 35 与 Build Tools 35.0.0。下列命令在仓库根目录执行。

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
apk=app/build/outputs/apk/debug/app-debug.apk
python3 tools/check_apk.py "$apk"
"$ANDROID_HOME/build-tools/35.0.0/aapt" dump badging "$apk"
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose "$apk"
sha256sum "$apk"
```

本次构建的包名为 `com.example.piliplus.nativeapp`，版本 0.2.0，minSdk 24、targetSdk 35。为了与原版并存，使用独立包名和本地新生成的调试签名。原版的目标 SDK 是 37。调试密钥不入库，不同机器构建的签名和哈希可不同。

## 0.2.0 结果

应用源码 [2d28a53d6](https://github.com/Terryxtl/PiliPlus/commit/2d28a53d660dae595df49fbb1eddb5e3a1d09420)。交付 APK 共 17,752,617 字节，SHA-256 为 `e03a2d0e70a99079bd06bc4b328ee4a234134c9dbbd87227ec1555f5a0d09f9c`。v2 签名校验和 `zipalign -c -P 16 4` 通过。版本代码由 1 递增为 2，包名与调试签名证书同 0.1.0，未在设备上实际验证升级安装。

Gradle 构建、Robolectric 测试和 Lint 成功。23 项测试全部通过，0 失败，0 跳过。另执行 `./gradlew :app:testDebugUnitTest --rerun` 强制复测，结果一致。Lint 0 错误、17 警告，含依赖版本提示、外部 App Links、备份规则、屏幕尺寸读取与 Kotlin 扩展建议。

- DataTest • `timedDanmakuSortedAndUnsupportedModesExcluded`, `streamMatchesAuthorizedQualityAndAudio`, `accessRestrictionIsNotAnEmptyFeed`, `drmFailsClosed`, `localLibraryKeepsShelvesSeparate`
- EntryTest • `weeklyFailureAndSwipeBackToFeed`, `tabsAndSearchById`, `settingsAndOfflineEntry`, `launcherSearchVideoAndLibrary`
- OnlineApiTest • `followingAndTimelinePagination`, `privateFolderAndOnlineSearch`, `mutationsAndPostFailureSurface`, `historyCursorResumeAndCompletion`
- SessionTest • `noCookiesNoLoginAndQrHostPinned`, `qrRoundTripPollAndRestore`, `cancelledAndMismatchedSessionNeverSaved`, `expiredSessionAndStaleActionsRejected`, `challengeDoesNotFollowRedirectOrEraseSession`, `encryptionRoundTripRandomIvTamperAndDelete`
- SignedEntryTest • `logoutThenQrLoginThroughLauncher`, `onlineHistoryDeleteRequiresConfirmation`, `foldersToDetailAndSaveMembershipDiff`
- SmokeTest • `videoLink`

本批登录、在线资料与账号写入均使用模拟数据。账号请求没有连接真实服务，播放进度上报只检查请求结构。[账号实现及未测范围](ACCOUNTS.md)列出哪些路径需要真机和受控测试环境继续核实。此前游客探测仅代表 0.1.0 的一次快照。

## 0.1.0 历史结果

应用源码版本 [9c9150863](https://github.com/Terryxtl/PiliPlus/commit/9c9150863ccbb99549a431db99ae20c7ac67792a)。交付 APK 大小 17,058,069 字节，SHA-256 为 `8676e9ef1a8fd186cd6ccdd22a55447c9e23a751cfad8932d6433a3089f1db13`。apksigner v2 和 `zipalign -c -P 16 4` 校验通过。安装入口是 `com.example.piliplus.nativeapp.MainActivity`。

构建与测试成功，10 项通过，失败、跳过均为 0。Lint 0 错误、17 警告，含 AGP 与依赖升级提示、外部域名 App Links 验证、备份规则、屏幕高度读取及 Kotlin 扩展建议。

- DataTest • `timedDanmakuSortedAndUnsupportedModesExcluded`, `streamMatchesAuthorizedQualityAndAudio`, `accessRestrictionIsNotAnEmptyFeed`, `drmFailsClosed`, `localLibraryKeepsShelvesSeparate`
- EntryTest • `weeklyFailureAndSwipeBackToFeed`, `tabsAndSearchById`, `settingsAndOfflineEntry`, `launcherSearchVideoAndLibrary`
- SmokeTest • `videoLink`

## 验证边界

- 入口测试在 Robolectric API 35 的 MainActivity 上运行，使用模拟的游客 HTTP 响应和 AndroidSQLiteDriver 内存库。覆盖应用首页、热搜到视频搜索、详情、评论、添加和移除收藏、返回、切换动态、输入 BV、接口拒绝后显示重试、暗色设置、离线入口和横滑回推荐。播放器在这些用例中收到拒绝响应，没有解码媒体。
- 数据测试覆盖网页链接与分 P、记录与收藏分离、搜索历史上限、弹幕时间排序及过滤、流清晰度和音视频配对、受保护流拒绝、接口错误传播。
- APK 检查验证 ZIP 完整性、ABI 集合、ELF 文件头与 Flutter 资源缺失。每个架构均含 AndroidX 图形路径和 SQLite 库。arm64-v8a 为 ELF64 / EM_AARCH64 (183)，armeabi-v7a 为 ELF32 / EM_ARM (40)。
- 云端 `adb devices` 无设备，未开放 KVM。没有在 ARM 真机安装或检查 JNI 加载、硬件解码、音画同步、触控、旋转、系统文件授权、进后台或与原版的视觉差异。模拟测试不能替代这些步骤。

## 0.1.0 游客请求

可用下列命令单独观察公开接口。该探测不使用账号，输出数量、响应的清晰度代码或错误。每个请求独立记录结果，任务成功仅表示探测运行完成。请检查标准输出。网络、版本、地区和权限可影响结果。

```sh
./gradlew -I tools/guest-probe.gradle :app:testDebugUnitTest --tests '*GuestProbe'
```

本次经云环境代理在 Robolectric 中调用应用 Bili.kt 的游客请求。下表为抽样，未保存媒体链接或账号信息。

|入口|当次结果|
|---|---|
|推荐、热门|各 20 条|
|热搜、关键词 Android 的视频检索|20 个热词、17 条视频|
|BV17x411w7KC|详情 10 个分 P，首 P CID 279786，播放信息返回清晰度代码 16，普通弹幕 1,200 条，一级评论 3 条|
|番剧、影视|修正索引参数后各 20 条|
|每周必看、入站必刷|402 个期号、98 条视频|
|直播、分区榜单|接口返回 -352，未通过，保留失败提示|

播放信息仅验证可解析出地址和清晰度。没有测量 CDN 可达性、首帧或连续播放。未测账号登录、用户关系、在线发帖等写操作。

## 下一批切入位置

1. 先在两台目标设备安装，用同一个公开视频核对原版与当前版的首页、搜索、分 P、横竖屏、记录与返回。拍摄对照图，记录每一步触控与网络结果。重点检查 Player.kt 中的音视频合流、分段进度、速度与横屏控制。Danmaku.kt 还需从 XML 普通弹幕补齐分段、高级弹幕、合并、屏蔽和互动。
2. 在 Session.kt、Login.kt 和 AccountApi.kt 上补系统密钥失效、服务端会话轮换、跨设备确认、真实授权接口契约与网络中断测试。优先补齐在线稍后再看的初始状态和同步失败重查、分组与多账号。Online.kt 的账号数据和游客库分开，禁止自动上传既有本机记录。
3. 从 Personal.kt 的 ShelfPage 和 Player.kt 的 LocalPlayer 扩展支持明确获准离线的媒体，补齐下载队列、清晰度与选集、暂停、恢复、删除和断网播放。只导入授权文件的现有路径不覆盖站内缓存。
4. 按逐屏表继续实现原生直播间、番剧及影视详情、动态互动与发布、消息、专栏、播放器附加工具、投屏、主题及完整设置。网页跳转不算原生验收通过。
