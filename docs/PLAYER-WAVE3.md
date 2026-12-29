# 第三轮播放器增量

基线为 Terryxtl/PiliPlus 的 native-android 提交 `9ac59fb1f777fd0b5cc0f60a85affaec49ac2c6a`。对照 bggRGjQaUbCoE/PiliPlus 固定提交 `cc14046fe1af6a1722e3929fa44e835d1a82ef5e` 以及第二轮验收包 remaining.md 第 2 项。下列入口使用 Kotlin、Compose 和 Media3，未改变 ABI、依赖或下载授权。

## 入口与上游对照

| 固定上游文件 | Android 入口与数据消费 |
|---|---|
| lib/utils/app_scheme.dart、lib/utils/page_utils.dart 的 viewPugv、lib/pages/member_cheese/widgets/item.dart、lib/pages/fav/cheese/view.dart | 用户空间课程、收藏的课程、标准网页 /cheese/play/ss… 或 ep… → SeasonApi.contentRoute、MainActivity、SeasonPage。保留规范网址及移动端网址，内部使用 course、lesson 两个独立路由。显式时间参数使用 VideoLink.withLinkOptions。 |
| lib/http/search.dart 的 pugvInfo、lib/models_new/pgc/pgc_info_model/{result,episode,user_status,user_progress}.dart | CoursePlayback.coursePage 解析 /pugv/view/web/season 的 data.episodes。课时链接优先，季链接按记录账号的 last_ep_id、本地同账号最近课时、第一课依次定位。页面包含选集、倒序、单独缓存授权检查及官方页面。 |
| lib/http/video.dart 的 videoUrl、heartBeat，lib/http/api.dart、lib/models/common/video/video_type.dart、lib/utils/accounts/api_type.dart | 点击播放本集后才请求播放源。课程用上游列出的 /pugv/player/web/playurl，未实现 /ogv/player/playview 的 PUGV 分支。视频取流账号只用于播放和用户主动点击的目录复核。记录账号用于进度。视频账号和记录账号不同则不采用视频账号进度。课程本地记录使用 lesson 键，已开启同步且具备课程 aid 时才经原有暂停检查与同意机制上报 type=10。未提供课程投屏。 |
| lib/http/pgc.dart、lib/http/video.dart、lib/pages/video/introduction/pgc/controller.dart | AccountPlayback.episodeStart 在分账号场景以历史用途读取 /pgc/view/web/season/user/status，严格匹配集号，核对返回的季号和 CID。last_time 按秒换算，-1 或 0 从头开始。没有可用值时沿用当前主账号本地进度。同账号继续用播放源的毫秒进度。显式时间优先，无痕或关闭记忆时不额外查状态。 |
| lib/models/common/video/audio_quality.dart、lib/models/video/play/url.dart | 我的 → 设置 → 音视频设置 → DASH 与首选音轨。Tracks、AccountPlayback、Playback、PlaybackSource 对实际返回的 AAC、30251 FLAC、30250 与 30255 E-AC-3 选轨。杜比须有普通 E-AC-3 解码器。无对应轨道则显示实际可用选项。媒体请求不附带账号凭据。 |
| lib/pages/setting/models/play_settings.dart、lib/plugin/pl_player/controller.dart、lib/plugin/pl_player/view/view.dart、lib/plugin/pl_player/models/{fullscreen_mode,bottom_progress_behavior}.dart | 我的 → 设置 → 播放器设置。PlayerControls 中部上下滑全屏、可反向，左右侧保持亮度与音量，横向滑动支持相对时长和顶部角落取消。PlayerDisplay 负责六种方向请求、退出恢复、四种底部进度显示与电量。Player 控制 30 秒控制条、竖屏扩大、画中画隐藏弹幕、临时播放模式。字幕设置启用拖动时，字幕自身可调底部边距，无痕不落盘。 |
| lib/pages/video/widgets/player_focus.dart、lib/plugin/pl_player/controller.dart 的 takeScreenshot | PlaybackActions 在播放区域聚焦时响应空格、F、M、D、左右方向键与左右方括号。投稿全屏可经原有 ReplyFrames 安全检查、PixelCopy 与系统文件选择器导出 JPEG。无痕、听视频、受保护画面禁用或拒绝。 |
| lib/pages/video/view.dart、lib/models_new/video/video_stein_edgeinfo/{question,choice}.dart | 上游仅在结束时展示首题。本轮保留该逻辑，并额外支持首题有绝对 start_time 与 duration 毫秒字段的有界窗口。播放、暂停、快进、回退均按播放器时钟更新，点击时复核时间和选项。无脚本执行、无自动选择。无明确时间的题仍走结束面板。 |
| lib/pages/dlna/view.dart、lib/utils/dlna_utils.dart | 投屏 → 设备列表 → 选择设备。DlnaApi 兼容旧版乐播相对控制路径，仍要求同一局域网主机。播放后尝试按本机或前台设备进度跳转，不接受时提示。拒绝受限投屏，游客投稿仅在电视端接口明确返回 -404 时允许公开网页回退。 |

## 权益与验证边界

- 只有服务明确允许且无受限标志的正片才可播放。受限条目提供登录、选择视频取流账号、主动复核目录或官方页。复核只重新读取匹配的目录，不移除权限标志，也不自动取流。未支持购买、付费专享或仅凭会员徽章开放播放。DRM 信息、许可证、加密轨道没有合法授权接口时拒绝，未添加伪造参数、解密或替代取流。
- 课程服务字段、last_time 单位、定时题窗口是待复核的接口兼容假设。未验证真实账号、生产服务、各地区权益、所有编码及音频输出链路、硬件 HDR 或 Atmos 效果。普通 E-AC-3 支持不证明全景声输出。未实现任意时序多题、条件表达式、自动提交、课程特殊字幕、完整键位和截图片段编辑。
- 尚需真实双 ARM 设备确认系统方向限制、多窗口、画中画、前台服务与通知、进程被杀后续播、文件提供器和电视设备。请不要把 Robolectric、Media3 测试渲染器或合成网络结果当作设备验收。
