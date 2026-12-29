# 第三轮离线缓存与列表

基线为 Terryxtl/PiliPlus native-android 的 9ac59fb1f777fd0b5cc0f60a85affaec49ac2c6a，上游为 bggRGjQaUbCoE/PiliPlus 的 cc14046fe1af6a1722e3929fa44e835d1a82ef5e。本文补充第二轮 OFFLINE-QUEUE.md。暂停后原目录已不存在，本轮用两份验收包的 published.bundle 在本地还原同一基线，树为 f9e920e70fe9a78084edc54978a6bd36371ee372。重新实现过暂停前的课程入口，提交号已变化。

## 操作路径和对应源码

| 上游文件 | 本轮入口和实际行为 |
|---|---|
| lib/utils/app_scheme.dart、lib/http/search.dart、lib/pages/fav/cheese/view.dart、lib/pages/member_cheese/widgets/item.dart | “我的 → 在线收藏 → 课堂 → 离线选课”加载课程目录。IncomingLink.kt、MainActivity.kt 和 OfflineCourse.kt 处理官网 /cheese/play/ss 和 ep。已有原生在线播放路由时优先使用它，显式 offline=1 或没有在线播放路由时进入离线目录。课时未获许可时提示原因，不替换成其他课时。收藏行仍能直接点“缓存课程”。 |
| lib/pages/video/controller.dart 的 onDownload、lib/pages/video/download_panel/view.dart | 投稿简介的“缓存合集”打开 OfflineCollection.kt，按合集顺序选一条投稿，再取它自己的公开详情，匹配 BV、AV 和 CID 后进入多分 P 缓存面板。充电专属行不可选。分集目录保留上游序号，不给受限条目补号。 |
| lib/services/download/download_service.dart、lib/services/download/download_manager.dart、lib/pages/download/downloading/view.dart | OfflineService.kt 和 OfflineQueue.kt 在系统重建时核对已持久化的主账号编号，通知操作区分账号，凭据替换会取消旧请求并重查许可。“正在缓存 → 优先缓存”把待执行项放到其他待执行项前面，当前传输不中断。仍为单工作器，重试退避不因置顶取消。 |
| lib/http/download.dart、lib/models/common/video/video_quality.dart、lib/models/common/video/audio_quality.dart、lib/models_new/download/bili_download_entry_info.dart | OfflineDash.kt、OfflineSource.kt、OfflineMetadata.kt、OfflineShelf.kt 保存并展示响应中的 DASH 分辨率、实际音轨编号、总时长、分段数。增加 240P、智能修复、HDR Vivid，初始音质读取播放器首选值。仅保存实际获授权且匹配的画质，不把选择菜单当作可用性证明。 |
| lib/services/download/download_service.dart 的 updatePlayInfo、updatePgcSegmentsAndVolume、lib/pages/video/view.dart | 确认加入队列时按主账号记住字幕、章节或片头片尾、弹幕的选择。投稿缓存 view_points，剧集从 clip_info_list 提取片头和片尾结束点。CachePlayer.kt 和 Player.kt 让本地播放器在“显示视频分段信息”开启时可手动跳转，还可按分段时长累计值跳转 MP4 段首。支持离线字幕偏好、主副轨、提前或延后、字号、DASH 听视频、顺序播完接续和关闭续播时不再写入位置。 |
| lib/pages/later/child_view.dart、lib/pages/video/medialist/view.dart、lib/pages/fav_sort/view.dart | “在线稍后再看”或收藏夹内“同步播放列表 → 选择视频”可预览、反选，再追加去重或替换。CloudPlaylist.kt 先分页读取并检查重复，凭据变化会放弃同步。我的本机收藏或稍后再看的“播放列表 → 编辑”按标题或 BV 搜索并置顶、上移、下移、移出、确认清空。VideoPlaylist.kt 保护当前播放项，云端无写入。 |

## 权限和限制

- 下载和缓存文件归主账号，既不借用其他用途账号的 Cookie，也不将会话、签名媒体地址或章节缩略图写入索引。账号尚未确认时隔离游客目录。游客不会接管登录队列。课程要求季级明确可看和可下载、分集明确可下载、可用状态、正数 ID 和 CID。服务返回的试看、付费、地区、加密和 DRM 等限制继续拒绝。正式接口缺失许可字段可能导致无可选分集。
- 课时播放可转到由播放器模块提供的原生入口，单独应用本补丁时在线播放回官网。入口不授予任何下载权限。合集缓存一次选一条投稿，可批量选该投稿的分 P，尚不能跨投稿一键缓存。未实现重新下载已完成文件的独立字幕或弹幕、封面与音量更新、跨应用导入和存储迁移。
- 沿用 Android 应用私有目录。上游 extra_settings.dart 的“缓存路径”只针对桌面端，“最大缓存大小”由 lib/utils/cache_manager.dart 处理，未将其错误映射为离线任务配额。离线字幕、章节与弹幕延续本项目显式选择，和上游默认合并的字幕分段选项有差异。章节手动跳转未补齐音量均衡、自动跳片头和进度条视觉标点。云同步为确认后写入本机快照，未做云端反向编辑或双向分页追踪。
- 本轮没有真实账号、服务端写操作、付费或 DRM 验证。Robolectric 不能证明厂商后台策略、真实系统回收、强制停止、开机自启、通知授权、实机画中画或两种 ARM 硬解表现。系统没有重启服务时仍需打开应用。没有更改 ABI、签名、工作流或依赖。

## 串行集成

使用以基线为前提的 offline.bundle 或 offline.mbox 二选一。集成多模块时建议从候选分支取基线至 HEAD 的最终差异，避免恢复过程中的临时路由。AndroidManifest.xml 保留一份 /cheese/play/，保留已有 dataSync 服务。合并 IncomingLink.kt、MainActivity.kt 时区分 course-cache、course、lesson 三种前缀。FavExtras.kt 的课程提示应与播放器统一。Player.kt 保留原播放参数，在末尾增加 cachedItem，保留已缓存进度归属、字幕、离线章节入口和合集按钮。与身份模块核对 OfflineAccounts 中的 Identity 分支、Active.session 和续期通知。不要改写其他模块的认证、授权或设置。集成器应在最终树上执行完整构建、回归和设备验收。
