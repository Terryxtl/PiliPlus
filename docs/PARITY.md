# Android 逐屏验收矩阵

基准 [bggRGjQaUbCoE/PiliPlus](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/router/app_pages.dart) • `cc14046fe1af6a1722e3929fa44e835d1a82ef5e` • Fork 的 main 在开工时为 `360a6ab35ebb18d4795ec0e88ec37c9edc13e673`，不更新该分支。

按原版 `lib/pages/**/view.dart` 穷举 164 个页面和面板。每行对照同一数据的布局、暗色、旋转、入口、返回位置、加载、空白、失败重试及持久化。只有原版 Android 和两种目标架构真机逐项比对后才能标为通过。部分表示存在原生路径，不能据此判断一致。只列目标行为，不含第三方服务许可。

当前 161 项部分移植，3 项待做，0 项通过双架构对照验收。入口测试、接口实测与设备验证分别记录在 [验证记录](VERIFICATION.md)。

0.3.1 接力范围为 `video`。用本地合成样本及 Robolectric 测试入口手势、画中画回调、后台暂停和受限媒体控制。公网 DASH 视频分轨曾返回 403，没有验证公网合流或真实系统浮窗。下一轮仍需 ARM 双架构实机对照。

0.4.0 覆盖缓存入口、队列与本地回放。仅限明确获准的单文件 MP4，已用本地合成样本检查。公网和双 ARM 对照待验。

0.5.0 新增直播间、分区与番剧影视详情。近期弹幕按前台快照刷新，订阅只存本机。播放只用合成媒体检验，未完成公网播放或设备对照。

账号与消息源码接力在 0.5.0 基线上新增多账号和原生只读消息页。网页会话与响应均只经合成测试，见[账号说明](ACCOUNTS.md)。没有新的签名交付。

|原版入口|要检查的行为|移植状态|
|---|---|---|
|[about](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/about/view.dart)|版本、声明、来源|部分 · 设置内显示版本和署名|
|[article](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/article/view.dart)|专栏正文、评论、分享|部分 · 原生正文（opus 段落与 HTML）、文集上下篇、分享、评论，缺点赞投币收藏|
|[article_list](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/article_list/view.dart)|文集切换文章|部分 · 文集目录与跳转|
|[audio](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/audio/view.dart)|音频播放与队列|部分 · 原生播放（网页接口代替原版 gRPC）、播放/暂停、进度、上一首/下一首、播放模式、倍速、UP 主音频队列、简介、看MV、进空间、分享、评论、宽屏两栏、后台播放服务；缺点赞/投币/收藏、列表排序、定时关闭、听视频、举报|
|[blacklist](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/blacklist/view.dart)|黑名单分页、移除|部分 · 登录后黑名单分页、确认后移出，入口在我的与关注分组|
|[bubble](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/bubble/view.dart)|气泡选择|部分 · 小站帖子列表（分类、排序、加载更多），接口未与原版源码对照；只能从内置浏览器的小站链接进入，应用内暂无入口|
|[common/dyn/like_list](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/common/dyn/like_list/view.dart)|动态点赞者、进空间|部分 · 网页接口点赞者列表、进空间|
|[common/dyn/repost_list](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/common/dyn/repost_list/view.dart)|转发列表、进详情|部分 · 网页接口转发列表、进详情|
|[contact](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/contact/view.dart)|联系人选择、发送|部分 · 分享给联系人：最近私信、关注、粉丝、搜索，多选并附言，确认后经网页私信接口发送，失败者可重试|
|[danmaku](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/danmaku/view.dart)|弹幕列表、定位、复制|部分 · XML 普通滚动与顶底弹幕，缺高级样式、交互和分段|
|[danmaku_block](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/danmaku_block/view.dart)|关键词与用户屏蔽|部分 · 本机关键词、正则、用户屏蔽，未同步账号云端规则|
|[dlna](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/dlna/view.dart)|设备发现、连接、进度同步|部分 · SSDP 搜索局域网渲染器（仅私有 IPv4），电视端 playurl 取地址后投屏，暂停/播放、进度、断开与进度同步；未在真机和电视上验证|
|[download/detail](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/download/detail/view.dart)|已缓存分集、播放删除|部分 · 按分集播放、续播与确认删除，缺独立详情页|
|[download/download](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/download/download/view.dart)|已完成与下载中切换|部分 · 已缓存和正在缓存切换、可用空间与仅 Wi-Fi，保留文件导入|
|[download/downloading](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/download/downloading/view.dart)|进度、暂停恢复、失败重试|部分 · 单任务串行、断点校验、暂停继续、取消与重试、重启恢复，缺系统后台调度|
|[download/page](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/download/page/view.dart)|缓存分组与管理|部分 · 按 BV 分组、单项管理，缺合集和批量管理|
|[download/search](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/download/search/view.dart)|本地缓存检索|部分 · 已缓存、队列与导入文件检索，缺原版独立搜索页|
|[dynamics](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/dynamics/view.dart)|全部、投稿、番剧、刷新|部分 · 登录后全部、投稿、番剧、专栏，游客按本机关注展示。缺互动与完整转发|
|[dynamics_create](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/dynamics_create/view.dart)|图文编辑、表情、发布|部分 · 纯文字正文与标题、@用户、话题、表情、定时发布、评论设置、可见范围，确认后发布；缺图片|
|[dynamics_create_reserve](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/dynamics_create_reserve/view.dart)|预约创建|部分 · 公开或大航海直播预约，标题与时间，确认后添加或修改|
|[dynamics_create_vote](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/dynamics_create_vote/view.dart)|投票选项与截止时间|部分 · 文字投票：标题、说明、选项增删、单选/多选、截止时间，确认后发起或保存；缺图片投票|
|[dynamics_detail](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/dynamics_detail/view.dart)|正文媒体、评论、点赞|部分 · 原生正文、图片、链接卡片、转发原动态、评论、转发，缺点赞操作|
|[dynamics_mention](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/dynamics_mention/view.dart)|搜索并插入用户|部分 · 搜索用户、分组结果、多选后插入|
|[dynamics_repost](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/dynamics_repost/view.dart)|转发及评论|部分 · 动态详情转发，附言、@用户与表情，确认后转发|
|[dynamics_select_topic](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/dynamics_select_topic/view.dart)|话题搜索与插入|部分 · 话题搜索、浏览与讨论数、分页，选中后附到动态；话题页可直接参与话题|
|[dynamics_tab](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/dynamics_tab/view.dart)|按类型分页、过滤|部分 · 分类、刷新与偏移量分页，缺屏蔽规则|
|[dynamics_topic](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/dynamics_topic/view.dart)|话题详情、排序|部分 · 话题头部与动态流、排序|
|[dynamics_topic_rcmd](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/dynamics_topic_rcmd/view.dart)|推荐话题、跳转|部分 · 推荐话题列表与跳转|
|[emote](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/emote/view.dart)|表情面板切换、插入|部分 · 账号或默认表情分组、底部切换、点按插入光标处，用于评论框和发动态|
|[episode_panel](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/episode_panel/view.dart)|选集、倒序|部分 · 投稿选集横条，剧集分组、倒序和选集。缺完整面板|
|[fan](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/fan/view.dart)|粉丝分页、移除|部分 · 粉丝分页、确认后移除粉丝、他人粉丝列表、进空间|
|[fans_medal](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/fans_medal/view.dart)|勋章佩戴与切换|部分 · 勋章列表、亲密度与今日上限、分页，确认后佩戴或取消佩戴|
|[fav](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/fav/view.dart)|收藏分类、刷新|部分 · 在线收藏夹与本机列表分离，专栏、课程、笔记、话题收藏为独立页面，缺原版分类页签|
|[fav/article](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/fav/article/view.dart)|收藏专栏、取消|部分 · 收藏专栏分页、原生阅读，确认后取消收藏|
|[fav/cheese](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/fav/cheese/view.dart)|课程收藏、详情|部分 · 收藏课程分页，确认后取消收藏；详情在浏览器打开|
|[fav/note](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/fav/note/view.dart)|笔记阅读、编辑|部分 · 草稿与已发布笔记，公开笔记原生阅读；缺应用内编辑，其余在浏览器打开|
|[fav/pgc](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/fav/pgc/view.dart)|追番追剧状态|部分 · 本机追番追剧列表、检索与移除，未同步在线状态|
|[fav/topic](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/fav/topic/view.dart)|收藏话题、详情|部分 · 收藏话题分页、进话题页，确认后取消收藏|
|[fav/video](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/fav/video/view.dart)|视频收藏夹列表|部分 · 读取在线收藏夹和计数、刷新。缺完整批量管理|
|[fav_create](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/fav_create/view.dart)|新建编辑、可见性、删除|部分 · 新建、简介、公开开关，缺编辑、封面和删除|
|[fav_detail](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/fav_detail/view.dart)|内容分页、播放、多选移动|部分 · 分页、排序、打开视频、单条移除。缺多选移动、复制与失效内容|
|[fav_folder_sort](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/fav_folder_sort/view.dart)|收藏夹排序、持久化|部分 · 上移下移排序，默认收藏夹固定在最前，确认后保存；缺拖动|
|[fav_panel](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/fav_panel/view.dart)|勾选收藏夹、取消|部分 · 读取勾选状态并提交增删差集。缺多种内容类型|
|[fav_search](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/fav_search/view.dart)|夹内检索|部分 · 在线夹内关键词搜索及本地检索，缺更多筛选|
|[fav_sort](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/fav_sort/view.dart)|视频拖动排序|部分 · 夹内视频上移下移，确认后保存调整；缺拖动|
|[follow](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/follow/view.dart)|关注分组、取关|部分 · 在线关注列表、分页、常访排序、空间关注和取关，分组新建、改名、删除与移动|
|[follow_search](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/follow_search/view.dart)|关注搜索|部分 · 仅检索本机关注，缺站内关注搜索|
|[follow_tag_sort](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/follow_tag_sort/view.dart)|分组排序|部分 · 默认分组置顶、自定义分组上移下移，确认后保存；缺拖动|
|[follow_type](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/follow_type/view.dart)|关系类型切换|部分 · 共同关注与“我关注的人也关注了TA”共用的分页用户列表|
|[follow_type/follow_same](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/follow_type/follow_same/view.dart)|共同关注|部分 · 登录后从用户空间进入共同关注分页|
|[follow_type/followed](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/follow_type/followed/view.dart)|对方关注|部分 · 登录后从用户空间进入“我关注的人也关注了TA”分页|
|[group_panel](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/group_panel/view.dart)|新建修改分组、移动用户|部分 · 分组新建、改名、删除，为关注用户设置分组，均确认后保存|
|[history](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/history/view.dart)|播放历史、续播、删除、清空|部分 · 视频游标分页、按分 P 续播、单条确认删除、进度同步开关，缺在线批量操作与其它内容类型|
|[history_search](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/history_search/view.dart)|历史检索、跳转|部分 · 本机和在线历史检索，在线仅显示视频|
|[home](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/home/view.dart)|搜索框、消息、六页签、滑动刷新|部分 · 顶部搜索、六页签、滑动切换、消息中心与未读角标，缺自定义未读类型及推送|
|[hot](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/hot/view.dart)|最热分页、每周必看、入站必刷|部分 · 热门、周榜、必刷列表|
|[later](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/later/view.dart)|稍后再看、筛选、排序、批量移除|部分 · 在线添加、移除、分页及本机列表，缺分类、排序与批量移除|
|[later_search](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/later_search/view.dart)|稍后再看检索|部分 · 本机过滤及在线关键词查询，缺未看完筛选|
|[live](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/live/view.dart)|热门直播与分区|部分 · 推荐、刷新、分页和直播分区，进原生直播间。推荐公网返回 -352|
|[live_area](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/live_area/view.dart)|直播分区选择|部分 · 父分区与子分区横条，未做标签编辑|
|[live_area_detail](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/live_area_detail/view.dart)|分区详情与筛选|部分 · 按父分区和子分区筛选，未做自选排序与标签|
|[live_area_detail/child](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/live_area_detail/child/view.dart)|子分区房间列表|部分 · 合成服务验证手动翻页、进房返回保留列表与位置、换区隔离和失败重试。未验公网、真机及原版自动翻页|
|[live_dm_block](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/live_dm_block/view.dart)|直播弹幕屏蔽|部分 · 全局屏蔽、用户等级、非正式会员与未绑定手机开关，关键词与用户规则增删，均确认后存到账号，本机隐藏近期弹幕|
|[live_emote](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/live_emote/view.dart)|直播表情发送|部分 · 直播间表情面板，文字表情插入输入框，图片表情确认后发送|
|[live_follow](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/live_follow/view.dart)|关注直播、开播状态|部分 · 登录后关注的直播与开播状态|
|[live_room](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/live_room/view.dart)|直播源、清晰度、弹幕、礼物、SC|部分 · 房间资料、AVC 线路、画质、前台状态复查、近期文字弹幕、发言与表情、弹幕屏蔽。缺实时推送、礼物、SC 和完整控制器|
|[live_room/contribution_rank](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/live_room/contribution_rank/view.dart)|贡献榜分页|部分 · 在线榜、日榜、周榜、月榜分页|
|[live_room/send_danmaku](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/live_room/send_danmaku/view.dart)|直播发言与表情|部分 · 直播间发言与表情，确认后发送，未登录提示登录|
|[live_search](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/live_search/view.dart)|直播搜索|部分 · 网页搜索直播间与主播|
|[live_search/child](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/live_search/child/view.dart)|分类结果、进房|部分 · 分类结果、分页、进房|
|[log_table](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/log_table/view.dart)|登录、经验、硬币日志|部分 · 登录、经验、硬币记录分页签与表格|
|[login](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/login/view.dart)|多账号、扫码、短信、Cookie、退出|部分 · 网页扫码添加与更新、分账号加密、切换与退出，缺分用途账号、短信、手动 Cookie 和 HD 登录|
|[login_devices](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/login_devices/view.dart)|设备管理|部分 · 登录设备列表与本机标记，只读|
|[main](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/main/view.dart)|首页、动态、我的、返回栈、侧栏|部分 · 三栏导航与返回，缺侧栏|
|[main_reply](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/main_reply/view.dart)|主评论定位、回复|部分 · 视频、专栏共用评论列表，可发评与回复，缺定位|
|[match_info](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/match_info/view.dart)|赛事详情|部分 · 赛事信息、看直播与评论（共用评论列表，可发评与回复），宽屏两栏；缺实时刷新|
|[member](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member/view.dart)|用户空间、关注与分栏|部分 · 公开用户卡片、投稿、动态、合集、公开收藏、资料、关注与粉丝列表，本机与在线关注，缺资料编辑|
|[member_article](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_article/view.dart)|用户专栏|部分 · 网页接口专栏列表、原生阅读|
|[member_audio](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_audio/view.dart)|用户音频|部分 · 空间“更多”进入，音频列表分页，进原生音频页|
|[member_cheese](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_cheese/view.dart)|用户课程|部分 · 课程列表分页，点按在浏览器打开|
|[member_coin_arc](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_coin_arc/view.dart)|投币视频|部分 · 公开投币视频，未公开时提示|
|[member_comic](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_comic/view.dart)|漫画列表|部分 · 漫画列表分页，点按在浏览器打开|
|[member_contribute](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_contribute/view.dart)|投稿分类|部分 · 投稿视频（最新与最多播放）、合集与系列|
|[member_dynamics](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_dynamics/view.dart)|空间动态、搜索|部分 · 个人空间的首屏公开动态，缺空间动态搜索、完整分页|
|[member_favorite](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_favorite/view.dart)|公开收藏|部分 · 公开收藏夹与其中视频|
|[member_guard](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_guard/view.dart)|舰长列表|部分 · 前三名领奖台与舰队列表分页、进空间|
|[member_home](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_home/view.dart)|个人主页、置顶|部分 · 头像、签名、认证、会员与关注粉丝获赞，缺置顶与主页推荐|
|[member_like_arc](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_like_arc/view.dart)|点赞视频|部分 · 公开点赞视频，未公开时提示|
|[member_opus](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_opus/view.dart)|用户图文|部分 · 图文列表进原生动态|
|[member_pgc](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_pgc/view.dart)|用户追番追剧|部分 · 追番追剧列表|
|[member_profile](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_profile/view.dart)|个人资料查看|部分 · UID、签名、等级、生日、学校、职业等公开资料|
|[member_search](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_search/view.dart)|空间内搜索|部分 · 空间内视频与动态搜索|
|[member_search/child](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_search/child/view.dart)|空间搜索分类与分页|部分 · 视频、动态分类与分页|
|[member_season_series](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_season_series/view.dart)|合集与系列|部分 · 合集与系列列表及视频|
|[member_shop](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_shop/view.dart)|商品橱窗|待做|
|[member_upower_rank](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_upower_rank/view.dart)|充电排行|部分 · 充电排行、按档位筛选、进空间，充电转浏览器|
|[member_video](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_video/view.dart)|投稿视频、排序|部分 · 公开投稿、分页与排序|
|[member_video_web/archive](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_video_web/archive/view.dart)|网页投稿列表|部分 · 网页接口投稿：排序、类型筛选、页码翻页与跳页|
|[member_video_web/base](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_video_web/base/view.dart)|网页视频入口|部分 · 空间“更多”进入网页投稿页，共用页码翻页；合集详情页尚无入口|
|[member_video_web/season_series](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/member_video_web/season_series/view.dart)|网页合集详情|待做|
|[mine](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/mine/view.dart)|登录状态、个人统计、快捷菜单|部分 · 账号管理、消息中心、在线与本机资料、进度上报开关，缺完整统计|
|[msg_feed_top/at_me](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/msg_feed_top/at_me/view.dart)|被提及消息、跳转|部分 · 提及列表、游标与正文，缺原文跳转|
|[msg_feed_top/like_detail](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/msg_feed_top/like_detail/view.dart)|点赞详情|部分 · 按卡片读取点赞者与时间，缺原文和空间跳转|
|[msg_feed_top/like_me](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/msg_feed_top/like_me/view.dart)|收到的赞|部分 · 最新与累计去重、详情入口，缺删除和通知管理|
|[msg_feed_top/reply_me](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/msg_feed_top/reply_me/view.dart)|回复通知与定位|部分 · 回复列表、原评论正文与翻页，缺评论定位和回复操作|
|[msg_feed_top/sys_msg](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/msg_feed_top/sys_msg/view.dart)|系统通知|部分 · 系统标题、正文与游标，不更新远端已读状态|
|[music](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/music/view.dart)|音乐详情|部分 · 详情卡片、近 N 日热度折线、分享、点赞（登录后确认才发送）、评论、宽屏两栏；缺外部音乐 App 搜索、封面大图；从视频简介的 BGM 标签或音乐链接进入|
|[music/video](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/music/video/view.dart)|相关视频|部分 · 使用稿件网格，点击进视频；缺“共N条视频”计数|
|[my_reply](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/my_reply/view.dart)|我的评论与跳转|部分 · 本机发出的评论记录、点按跳转，只从本机记录移除；不读取站内评论|
|[pgc](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/pgc/view.dart)|番剧影视首页、时间表|部分 · 番剧与影视索引、分页、原生剧集详情，缺时间表与专题|
|[pgc_index](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/pgc_index/view.dart)|索引条件筛选|部分 · 条件筛选、排序、宽屏左侧筛选|
|[pgc_review](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/pgc_review/view.dart)|剧评列表|部分 · 短评长评列表|
|[pgc_review/child](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/pgc_review/child/view.dart)|长短评排序|部分 · 默认与最新排序、游标分页|
|[pgc_review/post](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/pgc_review/post/view.dart)|评分与发评|部分 · 剧评页写短评：星级、正文、分享到动态，确认后发布；长评转浏览器，缺已发短评的编辑入口|
|[popular_precious](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/popular_precious/view.dart)|入站必刷|部分 · 热门、周榜、必刷列表|
|[popular_series](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/popular_series/view.dart)|每周必看、切换期数|部分 · 热门、周榜、必刷列表|
|[rank](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/rank/view.dart)|分区排行、切换|部分 · 部分分区及排行|
|[rank/zone](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/rank/zone/view.dart)|分区内列表、播放|部分 · 部分分区及排行|
|[rcmd](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/rcmd/view.dart)|推荐双列、刷新、翻页、屏蔽|部分 · 公开推荐、下拉刷新和分页，缺屏蔽|
|[save_panel](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/save_panel/view.dart)|保存图文、评论|部分 · 动态生成带二维码的图片，可隐藏二维码，保存到相册或系统分享；评论卡片已实现但未接入口|
|[search](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/search/view.dart)|默认词、热搜、历史、联想|部分 · 热搜、联想、历史、BV 和网页链接，缺默认词|
|[search_panel](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/search_panel/view.dart)|搜索分类切换|部分 · 综合与六类检索，综合分组可切到对应分类|
|[search_panel/all](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/search_panel/all/view.dart)|综合结果分组|部分 · 番剧、影视、用户、直播分组与视频分页，“查看全部”切到对应分类；缺 av 号自动跳转、视频筛选、骨架屏|
|[search_panel/article](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/search_panel/article/view.dart)|专栏搜索结果|部分 · 结果列表，原生专栏详情|
|[search_panel/live](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/search_panel/live/view.dart)|直播搜索结果|部分 · 搜索结果进原生房间，支持直播间链接。缺独立直播搜索与主播分类|
|[search_panel/pgc](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/search_panel/pgc/view.dart)|番剧影视搜索|部分 · 番剧与影视结果进原生剧集页，支持 ss 和 ep 链接|
|[search_panel/user](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/search_panel/user/view.dart)|用户搜索与关注|部分 · 公开用户及本机关注|
|[search_panel/video](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/search_panel/video/view.dart)|视频检索、排序、时长、翻页|部分 · 排序、时长、下一页，缺按分区和时间筛选|
|[search_result](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/search_result/view.dart)|关键词修改与结果恢复|部分 · 综合与六类检索|
|[search_trending](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/search_trending/view.dart)|热搜榜进入搜索|部分 · 热搜、联想、历史、BV 和网页链接，缺默认词|
|[setting](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/view.dart)|分类、修改、持久化、重启验证|部分 · 主题、自动播放、弹幕、无痕、续播、画质|
|[settings_search](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/settings_search/view.dart)|搜索设置并定位|部分 · 搜索全部原生设置项与账号设置页，本机开关可直接切换，其余打开对应页并高亮定位；原版多数设置项原生尚未实现|
|[share](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/share/view.dart)|复制、系统分享、私信|部分 · 系统分享视频链接，视频、动态、专栏可私信分享给联系人|
|[space_setting](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/space_setting/view.dart)|空间隐私配置|部分 · 空间隐私开关，确认后保存，未保存离开时提示|
|[sponsor_block](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/sponsor_block/view.dart)|跳过片段、标记|部分 · 默认关闭，按类别跳过或提示，可提交片段，未做投票|
|[subscription](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/subscription/view.dart)|订阅列表|部分 · 订阅列表分页、宽屏两栏，确认后取消订阅|
|[subscription_detail](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/subscription_detail/view.dart)|订阅内容、取消|部分 · 订阅收藏夹或合集的视频分页，确认后取消订阅|
|[video](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/view.dart)|播放暂停、进度、手势、倍速、画质、字幕、弹幕、全屏、画中画|部分 · Media3 单时间轴、变速、手势、全屏、循环、前台媒体控制、公开 AVC/AAC 切换与 BCC 字幕。0.3.1 增加手动画中画、长按恢复与退后台暂停。缺自动小窗、后台音频服务和双架构验证，见[播放器记录](PLAYBACK.md)|
|[video/ai_conclusion](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/ai_conclusion/view.dart)|AI摘要与跳转|部分 · 摘要与提纲跳转，游客可能无权限|
|[video/download_panel](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/download_panel/view.dart)|选集、清晰度、缓存|部分 · 普通投稿选 P 与画质、重复检查与许可提示，缺分轨、批量合集和音质|
|[video/introduction/local](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/introduction/local/view.dart)|离线详情、切换分集|部分 · 分集列表进入本地回放与续播，缺播放器内切集和完整离线详情|
|[video/introduction/pgc](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/introduction/pgc/view.dart)|番剧介绍、追番、跳过片头尾|部分 · 简介、切季、正片与附加分集、本机追番追剧。缺在线同步和跳过片头尾|
|[video/introduction/ugc](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/introduction/ugc/view.dart)|简介、作者、分P、三连、标签|部分 · 标题、作者、分P、描述、标签（BGM 进音乐页、话题进话题页、其余按标签名搜索，长按复制）、本机与在线收藏、投币，缺点赞、合集|
|[video/medialist](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/medialist/view.dart)|播放队列、倒序、连续播放|部分 · 多 P 前后切换与自动连播，缺跨视频队列与倒序|
|[video/member](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/member/view.dart)|作者信息、空间|部分 · 作者跳转公开空间|
|[video/note](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/note/view.dart)|视频笔记与时间点|部分 · 简介页笔记列表、分页、时间点跳转、公开笔记读全文；记笔记转浏览器，缺应用内编辑|
|[video/pay_coins](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/pay_coins/view.dart)|投币并点赞|部分 · 投稿简介页投 1 或 2 枚、同时点赞、余额与已投数，确认后发送|
|[video/post_panel](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/post_panel/view.dart)|图文发评、表情、提及|部分 · 空降助手片段提交（确认后发送）；缺把新片段合入当前跳过列表|
|[video/related](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/related/view.dart)|相关推荐、进新详情|部分 · 相关推荐跳转|
|[video/reply](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/reply/view.dart)|评论热度时间排序、点赞、回复|部分 · 热度时间排序、置顶、图片、分页与楼中楼，可发评与回复，缺点赞|
|[video/reply_new](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/reply_new/view.dart)|新评论列表|部分 · 评论框：表情、插入内容、字数提示，确认后发表或回复；缺图片、转到动态和 @ 用户选择|
|[video/reply_reply](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/reply_reply/view.dart)|楼中楼、对话、排序|部分 · 楼中楼与宽屏并排，缺对话（需 gRPC）|
|[video/reply_search_item](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/reply_search_item/view.dart)|评论搜索|部分 · 评论框“插入内容”选择器（网页搜索）；缺番剧结果、空关键词推荐、长按保存封面|
|[video/reply_search_item/child](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/reply_search_item/child/view.dart)|评论结果定位|部分 · 分页标签列表；缺骨架屏|
|[video/send_danmaku](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/send_danmaku/view.dart)|发送弹幕、样式|部分 · 投稿播放器发弹幕：100 字、字号、位置、颜色与自定义色，确认后按当前时间发送并即时显示；番剧播放页暂无入口|
|[video/view_point](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/video/view_point/view.dart)|章节定位|部分 · 章节列表、点按跳转、进度条刻度|
|[webdav](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/webdav/view.dart)|备份还原与冲突|部分 · https 地址与账号、保存并测试、备份与恢复（均需确认），文件格式与原版不同不能互通|
|[webview](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/webview/view.dart)|网页内导航、链接分流|部分 · 内置浏览器：B 站链接转原生页，仅 http/https，拦截外部协议，下载交给外部应用；不注入登录 Cookie、无 JS 桥；应用内暂无入口|
|[whisper](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/whisper/view.dart)|私信会话、置顶删除|部分 · 单聊会话、未读数、摘要和分页，缺置顶、删除、用户卡片及推送|
|[whisper_block](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/whisper_block/view.dart)|消息黑名单|待做|
|[whisper_detail](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/whisper_detail/view.dart)|文字图片收发、撤回|部分 · 只读文字、图片和撤回占位、历史翻页。缺图片展示、发送、撤回和已读回执|
|[whisper_link_setting](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/whisper_link_setting/view.dart)|链接接收设置|部分 · 接收推送、置顶、免打扰、拉黑开关，确认后修改；缺举报|
|[whisper_secondary](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/whisper_secondary/view.dart)|折叠消息|部分 · 未关注人与应援团折叠会话列表、只读会话分页；应援团会话不能查看|
|[whisper_settings](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/whisper_settings/view.dart)|聊天设置|部分 · 未关注人消息开关（确认后修改）、折叠会话与黑名单入口；缺消息屏蔽词|

## 命名路由清单

- `/` → MainApp
- `/home` → HomePage
- `/hot` → HotPage
- `/videoV` → VideoDetailPageV
- `/webview` → WebviewPage
- `/setting` → SettingPage
- `/fav` → FavPage
- `/favDetail` → FavDetailPage
- `/later` → LaterPage
- `/history` → HistoryPage
- `/search` → SearchPage
- `/searchResult` → SearchResultPage
- `/dynamics` → DynamicsPage
- `/dynamicDetail` → DynamicDetailPage
- `/follow` → FollowPage
- `/fan` → FansPage
- `/liveRoom` → LiveRoomPage
- `/member` → MemberPage
- `/memberSearch` → MemberSearchPage
- `/blackListPage` → BlackListPage
- `/colorSetting` → ColorSelectPage
- `/fontSetting` → FontSettingPage
- `/displayModeSetting` → SetDisplayMode
- `/articlePage` → ArticlePage
- `/playSpeedSet` → PlaySpeedPage
- `/favSearch` → FavSearchPage
- `/historySearch` → HistorySearchPage
- `/laterSearch` → LaterSearchPage
- `/followSearch` → FollowSearchPage
- `/whisper` → WhisperPage
- `/whisperDetail` → WhisperDetailPage
- `/replyMe` → ReplyMePage
- `/atMe` → AtMePage
- `/likeMe` → LikeMePage
- `/sysMsg` → SysMsgPage
- `/loginPage` → LoginPage
- `/memberDynamics` → MemberDynamicsPage
- `/logs` → LogsPage
- `/subscription` → SubPage
- `/subDetail` → SubDetailPage
- `/danmakuBlock` → DanmakuBlockPage
- `/sponsorBlock` → SponsorBlockPage
- `/createFav` → CreateFavPage
- `/editProfile` → EditProfilePage
- `/settingsSearch` → SettingsSearchPage
- `/searchTrending` → SearchTrendingPage
- `/dynTopic` → DynTopicPage
- `/articleList` → ArticleListPage
- `/barSetting` → BarSetPage
- `/upowerRank` → UpowerRankPage
- `/spaceSetting` → SpaceSettingPage
- `/dynTopicRcmd` → DynTopicRcmdPage
- `/matchInfo` → MatchInfoPage
- `/msgLikeDetail` → LikeDetailPage
- `/liveDmBlockPage` → LiveDmBlockPage
- `/createVote` → CreateVotePage
- `/musicDetail` → MusicDetailPage
- `/popularSeries` → PopularSeriesPage
- `/popularPrecious` → PopularPreciousPage
- `/audio` → AudioPage
- `/mainReply` → MainReplyPage
- `/followed` → FollowedPage
- `/sameFollowing` → FollowSamePage
- `/download` → DownloadPage
- `/dlna` → DLNAPage
- `/myReply` → MyReply
- `/videoWeb` → MemberVideoWeb
- `/ssWeb` → MemberSSWeb
- `/memberGuard` → MemberGuard
- `/bubble` → BubblePage
- `/fansMedal` → FansMedalPage

## 设置与附属页对照

标题提取自各设置模型，含条件分支。仅在 Android 可见的设置纳入验收。

- [dm_settings](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/models/dm_settings.dart) 弹幕开关、启用点击弹幕、弹幕行高、显示会员彩色弹幕、合并弹幕
- [dyn_settings](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/models/dyn_settings.dart) 检查未读动态、显示动态警告/争议信息、动态关键词过滤、发布/转发动态反诈、屏蔽带货动态、动态/专栏详情页展示底部操作栏、动态展示、显示动态互动内容
- [extra_settings](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/models/extra_settings.dart) 退出时最小化、缓存路径、允许三方APP访问私有存储、空降助手、番剧片头/片尾跳过类型、禁用 SSL 证书验证、使用外部浏览器打开链接、横向滑动阈值、刷新指示器高度、显示热门推荐、搜索建议、记录搜索历史、预览 Live Photo、侧滑关闭二级页面、展示追番时间表、静默下载图片、长按/右键显示图片菜单、震动反馈、大家都在搜、搜索发现、搜索默认词、快速收藏、启用AI总结、消息页禁用"收到的赞"功能、启用HTTP/2、连接重试次数、连接重试间隔、设置代理、最大缓存大小、检查更新
- [play_settings](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/models/play_settings.dart) 倍速设置、倾斜角度阈值、音量均衡、超分辨率、自动播放、全屏显示锁定按钮、全屏显示截图按钮、全屏显示电池电量、双击快退/快进、左右侧滑动调节亮度/音量、滚轮调节音量、调节系统亮度、中间滑动进入/退出全屏、提前初始化播放器、滑动跳转预览视频缩略图、显示高能进度条、启用双指缩小视频、启用拖拽字幕调整底部边距、视频页显示相关视频、默认展开视频简介、横屏自动展开视频简介、横屏分P/合集列表显示在Tab栏、横屏播放页在侧栏打开UP主页、横屏在侧栏打开图片预览、显示视频警告/争议信息、显示视频分段信息、显示继续播放分P提示、分P/合集：倒序播放从首集开始播放、播放器音量、最高音量、双击快进/快退时长、滑动快进/快退使用相对时长、滑动快进/快退时长、自动启用字幕、最小化时暂停/还原时播放、启用键盘控制、自动佩戴直播间粉丝牌、SuperChat (醒目留言) 显示类型、全屏 SuperChat 设置、竖屏扩大展示、自动全屏、自动退出全屏、延长播放控件显示时间、后台播放、后台画中画、画中画不加载弹幕、全屏手势反向、全屏展示点赞/投币/收藏等操作按钮、观看人数、默认全屏方向、底部进度条展示、后台音频服务、播放顺序、播放器设置仅对当前生效、字幕选择偏好、默认全屏方向、超分辨率
- [privacy_settings](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/models/privacy_settings.dart) 黑名单管理、buvid设置、了解账号模式
- [recommend_settings](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/models/recommend_settings.dart) 首页推荐来源、保留首页推荐刷新、显示上次看到位置提示、点赞率、标题关键词过滤、分区关键词过滤、视频时长、播放量、已关注UP豁免推荐过滤、过滤器也应用于详情页相关视频、首页推荐来源
- [reply_settings](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/models/reply_settings.dart) 显示视频评论、显示番剧评论、评论折叠行数、记录评论、发评反诈、使用「哔哩发评反诈」检查评论、屏蔽带货评论、屏蔽评论@数量、屏蔽只包含@的评论、屏蔽复制简介评论、评论关键词过滤、线程式评论折叠阈值、评论区搜索关键词、默认展示评论区、评论展示、楼中楼评论展示
- [style_settings](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/models/style_settings.dart) 显示窗口标题栏、显示托盘图标、横屏适配、改用侧边栏、隐藏侧边栏文字、App字体设置、界面缩放、首页切换页面动画、首页显示刷新按钮、页面过渡动画、优化平板导航栏、MD3样式底栏、悬浮底栏、显示粉丝勋章、展示头像/评论/动态装饰、点击表情显示 Tooltip、列表宽度（dp）限制、播放页移除安全边距、视频播放页使用深色主题、动态页启用瀑布流、动态页UP主显示位置、动态页显示所有已关注UP主、动态页展开正在直播UP列表、动态未读标记、消息未读标记、消息未读类型、顶/底栏收起类型、用户页默认展示TAB、显示UP主页小店TAB、首页顶栏收起、首页底栏收起、图片质量、查看大图质量、深色下图片颜色叠加、气泡提示不透明度、主题模式、纯黑主题、应用主题、我的页卡片、默认启动页、滑动动画弹簧参数、首页标签页、Navbar编辑、返回时直接退出、屏幕帧率、页面过渡动画、消息未读类型、使用SSD（Server-Side Decoration）、用户页默认展示TAB
- [video_settings](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/models/video_settings.dart) 开启硬解、免登录1080P、B站定向流量支持、CDN 设置、直播 CDN 设置、CDN 测速、音频不跟随 CDN 设置、默认画质、蜂窝网络画质、默认音质、蜂窝网络音质、直播默认画质、蜂窝网络直播默认画质、首选解码格式、蜂窝网络首选解码格式、音频输出设备、缓冲大小、缓冲时长、直播缓冲大小、直播缓冲时长、自动同步、视频同步、硬解模式、默认画质、蜂窝网络画质、默认音质、蜂窝网络音质、直播默认画质、蜂窝网络直播默认画质、视频同步、缓冲大小、缓冲时长、直播缓冲大小、直播缓冲时长
- [bar_set](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/pages/bar_set.dart)
- [color_select](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/pages/color_select.dart)
- [display_mode](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/pages/display_mode.dart)
- [font_layout](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/pages/font_layout.dart)
- [font_setting](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/pages/font_setting.dart)
- [fullscreen_sc](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/pages/fullscreen_sc.dart)
- [logs](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/pages/logs.dart)
- [play_speed_set](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/setting/pages/play_speed_set.dart)
