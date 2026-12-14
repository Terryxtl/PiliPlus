# PiliPlus · 原生 Android 移植中

此分支尚未达到原版功能或视觉对等。详见[逐屏验收矩阵](docs/PARITY.md)和[测试与缺口](docs/VERIFICATION.md)。仅供学习与测试。

2026-12-14 从 [bggRGjQaUbCoE/PiliPlus 的 cc14046](https://github.com/bggRGjQaUbCoE/PiliPlus/tree/cc14046fe1af6a1722e3929fa44e835d1a82ef5e) 开始重写。保留原启动图标、[GPLv3](LICENSE)、[中英文声明与作者致谢](docs/notices/upstream.md)及[上游组件声明](docs/notices)。感谢 guozhigq/pilipala、orz12/PiliPalaX、PiliPlus 作者和所有贡献者。本分支采用 Kotlin、Jetpack Compose、Media3、OkHttp 和 AndroidX SQLite，未包含原账号管理器或着色器。

## 构建

使用 JDK 21、Android SDK Platform 35、Build Tools 35.0.0 和 Platform Tools。设置 ANDROID_HOME 或在 local.properties 填写 sdk.dir。

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.example.piliplus.nativeapp/.MainActivity
```

Android 7.0 及以上。单个 APK 限定 arm64-v8a 与 armeabi-v7a。使用独立包名以便与原版并存，不读取原版数据。Debug 签名仅用于开发。

下列命令是 0.5.0 的并存包配置。后续源码验证不提供覆盖更新。必须核对原签名证书并递增版本代码，才能用该包名升级旧预览。该选项可构建独立的“PiliPlus 直播预览”，与旧默认包、0.3.1 测试包和 0.4.0 缓存预览包的数据隔离。不要卸载旧版或传输签名私钥。

```sh
./gradlew -PsideBySide=true :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
adb install app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.example.piliplus.nativeapp.livepreview/com.example.piliplus.nativeapp.MainActivity
```

## 0.5.0 直播与剧集预览

首页 → 直播，可选推荐直播或直播分区，按父、子分区看房间。搜索页也可选择直播间或输入完整直播间链接。进房后能手动切换服务返回的 AVC 线路与画质，近期文字弹幕在前台每 15 秒更新。下播后点“刷新房间”复查。游客推荐接口曾返回 -352，错误时保留提示，不自动换源。

从首页或搜索进入番剧、影视，也可输入 ss 号或 ep 号。详情中切换季、分组、选集或倒序。点“本机追番追剧”后，在“我的 → 追番追剧”查看和移除。订阅不上传。仅在明确允许公开播放的分集提供“播放本集”，现阶段只支持单段普通视频。直播和剧集播放均只用合成样本做过入口测试。

## 0.4.0 离线缓存预览

在投稿简介点“缓存”，选择画质和分 P 后加入队列。在“我的 → 离线缓存”切换正在缓存与已缓存，按标题、BV 号或分集名搜索。默认仅 Wi-Fi，关闭后可能使用移动流量。暂停或退出进程后，服务支持安全续传时从断点恢复，否则重新下载。进程结束后要再次打开应用才会继续。

仅尝试明确允许游客离线保存的普通投稿，支持单文件 MP4。登录、会员、受保护、服务拒绝或画质不可用时会显示说明或失败原因。缓存文件仅供本机应用回放。删除缓存会删除副本，清空导入只移除导入记录与授权。当前用本地合成样本验证，公网与双 ARM 设备待验。详见[离线测试记录](docs/VERIFICATION.md)。

## 0.3.1 播放器

打开一个公开投稿或从“离线缓存”选择已导入的视频。播放器下方的操作栏可以左右滚动。控制器隐藏后双击左右侧跳转 10 秒，双击中央暂停或继续，长按加速、松手恢复，横向拖动调整播放位置。左侧上下滑动调整窗口亮度，右侧调整播放器音量。

系统支持时可点“画中画”进入小窗，展开后回到原布局。完全退到后台会暂停，回到前台后手动继续。无痕模式停用画中画入口和媒体会话。

默认请求普通视频流。“设置 → 请求分离音视频轨道（DASH）”可在下次打开视频时请求分轨格式。画质、音频码率和字幕取决于公开响应。该版本的分轨切换以合成样本验收，公网视频分轨曾返回 HTTP 403。详见[播放器记录](docs/PLAYBACK.md)。

## 账号、消息与本机资料

从“我的 → 扫码登录”进入。使用哔哩哔哩官方客户端扫描屏幕上的二维码，确认是自己发起的请求。登录后在“我的 → 账号管理”扫码添加或切换账号。确认退出会移除当前账号，其他账号需手动选择。账号路径只用模拟服务验收，尚未核实生产接口与真机行为。

- 登录后，“我的”分别显示在线关注、收藏、历史、稍后再看和本机资料。原本机列表不会自动上传。在线记录没有离线镜像。搜索历史与手动加入的本机条目仍归此设备，退出不会删除它们。
- 视频简介中点“在线收藏”更改收藏夹，点“在线稍后再看”并确认后提交。在线历史的播放进度上报默认关闭，开关仅在本次会话有效，无痕模式禁止上报。开启后，开始播放、间隔约 30 秒、暂停与离开播放页时按进度变化提交。同步发生错误后开关会关闭。
- 登录后“动态”显示在线内容，游客模式读取本机关注用户的公开动态。专栏详情和非视频动态原文仍跳转浏览器。
- 首页信封或“我的 → 消息中心”打开原生只读列表，可查看回复、提及、点赞、系统通知和私信。支持刷新、手动翻页和失败重试。“本次已查看”只在当前页面有效，未读数取自服务端，不主动提交已读回执。
- [会话设计与验证边界](docs/ACCOUNTS.md)列出测试覆盖、异常处理和剩余风险。APK 不含账号、登录二维码或调试签名私钥。
