# 原生播放器与剧集播放专项

本轮 Android 基线为 `Terryxtl/PiliPlus@bd43f99a41093ff3f556df961394cd7ddaabe96e`。对照 `bggRGjQaUbCoE/PiliPlus@cc14046fe1af6a1722e3929fa44e835d1a82ef5e` 的下列文件。

- `lib/http/video.dart`、`lib/models/common/video/{video_decode_type,video_quality}.dart`、`lib/pages/video/controller.dart` 对应播放源及轨道。
- `lib/plugin/pl_player/models/play_repeat.dart`、`lib/pages/video/introduction/{ugc,pgc}/controller.dart` 对应播放顺序与分集。
- `lib/http/pgc.dart`、`lib/models/video/play/url.dart`、`lib/models_new/sponsor_block/segment_item.dart` 对应追番与片头片尾。
- `lib/pages/sponsor_block/block_mixin.dart`、`lib/http/sponsor_block.dart` 对应空降助手投票。

## 实际入口

1. 我的 → 设置 → 请求分离音视频轨道（DASH）。再次打开投稿，左右滑动播放控制栏选清晰度、编码及普通 AAC 码率。DASH 按实际返回的画质及设备报告的 AVC、HEVC、AV1 类型列出，优先 AVC。切换时保留同一个播放器、进度和暂停状态。新画质缺少偏好编码时选用该档可用编码，切回时仍优先原选择。单段和多段普通流没有可选分轨。
2. 有公开 BCC 字幕时，先选主字幕，再点当前语言 → 选择副字幕。主副字幕共享偏移和字号，可单独关闭副字幕。两条字幕不会自动翻译。番剧分集需有有效 BV 才能请求此目录。
3. 我的 → 设置 → 播放器设置 → 默认后台播放。默认关闭，当前播放器也能用“后台播放”单独切换，退后台时由原 AudioPlaybackService 持有受限 MediaSession。退出播放页后释放。无痕模式隐藏后台与画中画入口。“后台画中画”在 Android 12 及以上更新系统自动进入参数，Android 8–11 通过离开页面提示申请进入。暂停、听视频、设备不支持或无痕时不自动进入。仍保留手动按钮。
   自动全屏在首次实际播放时触发。普通视频结束且无需连播时按设置退出全屏。全屏点“锁定”隐藏播放控制和手势，点“解锁”或按返回恢复。
4. 单集循环、自动连播和列表循环互斥。列表循环在末尾回到首 P、合集首项或当前番剧分组首集。番剧以前台可见顺序为准，不穿过相邻受限集。互动视频优先处理剧情选择。从播放列表进入时优先使用该账号的列表，分 P 仍在切换视频之前播放。缓存列表独立保存播放模式。
5. 首页 → 番剧 / 影视 → 剧集卡片 → 选择分集 → 播放本集。默认只请求明确可公开播放的内容，按设置请求普通流或 DASH。提供上一集、下一集、全屏、画中画、投屏、听视频和轨道菜单。官方片头片尾默认显示跳过按钮，也可选择跳过或关闭。分集没有有效标记时隐藏该选项。官方片段不会提交给第三方。非无痕游客有实际播放时在观看记录中按 EP 保留进度，直接打开 SS 会选最近看过的分集，显式 EP 和时间参数优先。
6. 已登录时剧集详情保留本机追番，并独立显示账号追番。先查询账号状态，用户点击后才添加，取消须确认，使用现有账号作用域与 CSRF。登录且未使用无痕时，直接打开 SS 可通过账号状态中的 progress.last_ep_id 定位分集。EP 链接优先。播放本集时经账号作用域请求 /pgc/player/web/v2/playurl，读取 play_view_business_info.user_status.watch_progress.current_watch_progress 毫秒进度。显式时间优先，远端无记录时只使用同 UID 的本机进度。默认不上报。“我的 → 同步播放进度”主动开启后沿用暂停记录检查、撤回同意与串行心跳机制，番剧使用 type=4、sid、epid、cid，按响应提供 sub_type 与 BV，完成上报 -1。
7. 空降助手开启、片段含 UUID 时，提示内及跳过后短时提供投票。可投赞成、反对或更改类别。撤销跳过会回到片段开始。无痕模式没有投票入口。请求只用独立的空降助手标识，复用原有服务地址。

8. 我的 → 设置 → 音视频设置 → 打开 DASH，选择首选音轨。投稿只在选择 Hi-Res无损且处于非无痕登录状态时，通过账号接口申请 DASH。账号番剧使用同一音轨检查。只识别服务实际提供的 30251 FLAC 音轨，过滤受限、预览、加密和非许可媒体域。未提供时沿用可用普通音轨。切换音轨只记忆档位，无痕不写偏好。
9. 播放模式菜单保留上游五项。“自动连播”设置写入 RELATED 模式，先播放分 P、列表或合集，开启“视频页显示相关视频”才接续推荐。跳过本页最近播放的视频，防止两条推荐互相循环。旧备份中的顺序播放仍按 ORDER 处理。
10. 互动分支持久化及上报通用约束见[播放记录](PLAYBACK.md)。解码失败与网络、音频输出、受保护媒体错误分别提示，取消和中断不弹播放失败。

## 集成注意

- 按基线顺序应用整个增量。AppSettings.kt 的两个独立提交注册 preferredAudioQuality（Int）、backgroundPlayback（Boolean），以及打开 autoNext 时写入 videoPlayOrder=RELATED。合并设置模块后保留这些类型和重置行为。若设置页仍有“等待播放器支持”旧提示，应在设置模块校正。
- Library.kt 单独增加 interactive_path 表和历史删除联动。该表不进入备份，仅保存 owner、历史条目 id 及数字路径，不保存账号凭据、URL、脚本或选项文本。合并资料库迁移时保留按 UID 清理。账号接口使用 Accounts.scoped 和 observing 双层生命周期检查。未修改账号网络入口。
- 保留 AudioPlaybackService 单一会话所有权、原画中画清单和本地缓存调用。Playback 最后新增可选 continuation，离线模块既有命名参数不受影响。无工作流、构建配置或 ABI 改动。
- 未验收生产 API、账号真实读写、CDN、系统浮窗和通知、真机后台锁屏保活、双 ARM 硬件解码或真实杀进程。测试分别覆盖 Activity 重建和文件数据库重开。未支持付费专享剧集、DRM、杜比及定时互动问题。剧集仍需公开元数据允许播放。后台服务跟随播放页，无法保证后台进程被回收或跨集重建后连续播放。

## 专项复现

在已准备 Android SDK 35、JDK 21 和 Robolectric API 35 依赖的独立 checkout 执行。仅运行播放器相关测试。

```bash
./gradlew --max-workers=1 --no-parallel :app:testDebugUnitTest \
  --tests '*PlayerEntryTest' --tests '*SeasonEntryTest' --tests '*PlaybackTest' \
  --tests '*PlaybackExpansionTest' --tests '*EpisodePlaybackEntryTest' --tests '*SkipVoteEntryTest' \
  --tests '*VideoExtrasTest' --tests '*VideoExtrasEntryTest' --tests '*SponsorBlockEntryTest' \
  --tests '*WideVideoTest' --tests '*SteinEntryTest' --tests '*PlaybackContinuationTest' \
  --tests '*PlaybackWindowTest' --tests '*VideoPlaylistTest' --tests '*AppSettingsDataTest'
```
