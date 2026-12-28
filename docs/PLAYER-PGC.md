# 原生播放器与剧集播放专项

Android 基线为 `Terryxtl/PiliPlus@fab79e7a5354033fd084c132d2102c0c34b7762c`。对照 `bggRGjQaUbCoE/PiliPlus@cc14046fe1af6a1722e3929fa44e835d1a82ef5e` 的下列文件。

- `lib/http/video.dart`、`lib/models/common/video/{video_decode_type,video_quality}.dart`、`lib/pages/video/controller.dart` 对应播放源及轨道。
- `lib/plugin/pl_player/models/play_repeat.dart`、`lib/pages/video/introduction/{ugc,pgc}/controller.dart` 对应播放顺序与分集。
- `lib/http/pgc.dart`、`lib/models/video/play/url.dart`、`lib/models_new/sponsor_block/segment_item.dart` 对应追番与片头片尾。
- `lib/pages/sponsor_block/block_mixin.dart`、`lib/http/sponsor_block.dart` 对应空降助手投票。

## 实际入口

1. 我的 → 设置 → 请求分离音视频轨道（DASH）。再次打开投稿，左右滑动播放控制栏选清晰度、编码及普通 AAC 码率。DASH 按实际返回的画质及设备报告的 AVC、HEVC、AV1 类型列出，优先 AVC。切换时保留同一个播放器、进度和暂停状态。新画质缺少偏好编码时选用该档可用编码，切回时仍优先原选择。单段和多段普通流没有可选分轨。
2. 有公开 BCC 字幕时，先选主字幕，再点当前语言 → 选择副字幕。主副字幕共享偏移和字号，可单独关闭副字幕。两条字幕不会自动翻译。番剧分集需有有效 BV 才能请求此目录。
3. 后台播放需要手动开启，仅对当前播放器有效。复用现有 AudioPlaybackService 与受限 MediaSession。切集、退出播放页或释放播放器结束该次后台会话。默认退后台暂停，无痕模式隐藏后台与画中画入口。系统画中画按原手动入口使用。
4. 单集循环、自动连播和列表循环互斥。列表循环在末尾回到首 P、合集首项或当前番剧分组首集。番剧以前台可见顺序为准，不穿过相邻受限集。互动视频优先处理剧情选择。从播放列表进入时优先使用该账号的列表，分 P 仍在切换视频之前播放。缓存列表独立保存播放模式。
5. 首页 → 番剧 / 影视 → 剧集卡片 → 选择分集 → 播放本集。默认只请求明确可公开播放的内容，按设置请求普通流或 DASH。提供上一集、下一集、全屏、画中画、投屏、听视频和轨道菜单。官方片头片尾默认显示跳过按钮，也可选择跳过或关闭。分集没有有效标记时隐藏该选项。官方片段不会提交给第三方。非无痕游客有实际播放时在观看记录中按 EP 保留进度，直接打开 SS 会选最近看过的分集，显式 EP 和时间参数优先。
6. 已登录时剧集详情保留本机追番，并独立显示账号追番。先查询账号状态，用户点击后才添加，取消须确认，使用现有账号作用域与 CSRF。播放源仍走游客接口。未接入登录账号的番剧进度读取和心跳。
7. 空降助手开启、片段含 UUID 时，提示内及跳过后短时提供投票。可投赞成、反对或更改类别。撤销跳过会回到片段开始。无痕模式没有投票入口。请求只用独立的空降助手标识，复用原有服务地址。

## 集成注意

- 本分支没有更改 MainActivity、清单、Gradle 配置、ABI 或 CI。保留现有 Android 两种 ARM ABI。Bili.kt 仅修改 stream 中选择 DASH 时的 fnval，保留离线接口。SeasonApi.kt 保留 contentRoute 和 episodeUrl 原签名。合并链接路由变更时须保留对方 contentRoute。
- Player.kt 的 Playback 可在模块内调用，尾部追加可选 episode、refreshEpisode、cycleStart。队列接线保留前后回调、离线 cacheKey、互动分支优先级及原 LocalPlayer。若另有队列循环策略，只在无外部队列时使用当前 cycleStart。原有 Overlay、SentBullets、DanmakuSendButton 签名未改。PGC 使用 CID 展示弹幕，未复用投稿发送入口。弹幕模块接入时只给有效 BV。
- VideoSession.kt 复用 Audio.kt 中的 AudioHub、AudioPlaybackService 和 audioServiceDeclared。若音频模块修改该服务，请保留单一会话所有权和用户关闭时的释放路径。PGC 的播放源复用现有 allowedMedia、checkAccess 检查与 mediaClient 拦截器。
- 测试使用 API 35 Robolectric、Compose MainActivity、合成媒体、模拟解码能力和本机拦截器。编码选项测试将每个地址映射到合成 H.264 文件，仅验证选择与换源。无法证明硬件支持具体分辨率、码流档次或真机解码。没有进行生产 API、真实账号、真实 CDN、双 ARM 设备、系统通知和浮窗或持续锁屏验收。未实现授权付费、DRM、杜比视界、无损音轨、自动进入画中画。选择自动连播时，普通投稿可在没有下一集时请求相关推荐。

## 专项复现

在已准备 Android SDK 35、JDK 21 和 Robolectric API 35 依赖的独立 checkout 执行。仅运行播放器相关测试。

```bash
./gradlew --max-workers=1 --no-parallel :app:testDebugUnitTest \
  --tests '*PlayerEntryTest' --tests '*SeasonEntryTest' --tests '*PlaybackTest' \
  --tests '*PlaybackExpansionTest' --tests '*EpisodePlaybackEntryTest' --tests '*SkipVoteEntryTest' \
  --tests '*VideoExtrasTest' --tests '*VideoExtrasEntryTest' --tests '*SponsorBlockEntryTest' \
  --tests '*WideVideoTest' --tests '*SteinEntryTest'
```
