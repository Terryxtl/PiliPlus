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
|W1 视频页|宽屏左播放器右简介/评论/相关；本地播放器；剧集详情两栏|`Player.kt`（`Video`、`LocalPlayer`、`Comments`）、`Season.kt`|完成，CI 编译与单元测试通过，待真机验证（2026-12-14）|
|W2 直播间|宽屏左播放器右近期弹幕与房间信息；直播首页分区|`Live.kt`|完成，CI 编译与单元测试通过，待真机验证（2026-12-14）|
|W3 列表与设置页|消息中心列表-详情两栏；我的、设置、账号、关注、本机与在线收藏、离线缓存、登录页限宽或两栏|`Messages.kt`、`Personal.kt`、`Online.kt`、`Social.kt`、`Login.kt`、`OfflineShelf.kt`|完成，CI 编译与单元测试通过，待真机验证（2026-12-14）|
|W4 首页与搜索|首页顶栏在宽屏的排布；搜索页宽屏左历史热搜、右结果|`MainActivity.kt` 的 `Home`/`Hot`、`Discovery.kt`|完成，CI 编译与单元测试通过，待真机验证（2026-12-14）|
|F1 专栏|article、article_list：原生专栏正文与文集切换，搜索结果和动态里的专栏改走原生页|新建 `Article.kt`、`ArticleApi.kt`；`Bili.kt` 中专栏搜索结果解析|完成，CI 编译与单元测试通过，待真机与线上接口验证（2026-12-14）|
|F2 评论|video/reply_new、reply_reply、main_reply：评论排序、楼中楼、对话展开，可复用到专栏和动态|新建 `Replies.kt`、`ReplyApi.kt`；`Player.kt` 的 `Comments`|完成，CI 编译与单元测试通过，待真机与线上接口验证（2026-12-14）|
|F3 用户空间|member_home、member_profile、member_contribute、member_season_series、member_favorite：个人主页、资料、投稿分类、合集系列、公开收藏|新建 `Space.kt`、`SpaceApi.kt`；从 `Personal.kt` 移出 `Member`|完成，CI 编译与单元测试通过，待真机与线上接口验证（2026-12-14）|
|F4 弹幕屏蔽|danmaku_block：关键词、正则与用户屏蔽，本机保存并作用于播放器弹幕|`Danmaku.kt`，新建 `DanmakuBlock.kt`|完成，CI 编译与单元测试通过，待真机与线上接口验证（2026-12-14）|
|G1 动态详情|dynamics_detail、common/dyn/like_list、common/dyn/repost_list、dynamics_topic、dynamics_topic_rcmd：动态正文与图片、评论、转发与点赞列表、话题页|新建 `Dynamic.kt`、`DynamicApi.kt`|完成，CI 编译与单元测试通过，待真机与线上接口验证（2026-12-14）|
|G2 视频附加信息|video/view_point、video/ai_conclusion、sponsor_block：章节、AI 摘要、空降助手跳过片段|新建 `VideoExtras.kt`、`VideoExtrasApi.kt`；`Player.kt` 只加挂接点|完成，CI 编译与单元测试通过，待真机与线上接口验证（2026-12-14）|
|G3 直播搜索与榜单|live_search、live_search/child、live_room/contribution_rank、live_follow：直播搜索、贡献榜、关注的直播|新建 `LiveSearch.kt`、`LiveExtrasApi.kt`；`Live.kt` 只加入口|完成，CI 编译与单元测试通过，待真机与线上接口验证（2026-12-14）|
|G4 番剧索引与剧评|pgc_index、pgc_review、pgc_review/child：条件筛选索引、长短评列表|新建 `PgcIndex.kt`、`PgcReview.kt`、`PgcApi.kt`；`Season.kt` 只加入口|完成，CI 编译与单元测试通过，待真机与线上接口验证（2026-12-14）|
|G5 空间补充分栏|member_article、member_opus、member_coin_arc、member_like_arc、member_pgc、member_search：用户专栏、图文、投币点赞视频、追番、空间搜索|`Space.kt`、`SpaceApi.kt`|完成，CI 编译与单元测试通过，待真机与线上接口验证（2026-12-14）|
|H1 关注关系|fan、follow_type（共同关注、对方关注）、blacklist、group_panel、follow_tag_sort|新建 `Relations.kt`、`RelationsApi.kt`|完成，CI 通过（2026-12-14）|
|H2 收藏补充|fav/article、fav/cheese、fav/note、fav/topic、fav_folder_sort、fav_sort|新建 `FavExtras.kt`、`FavExtrasApi.kt`|完成，CI 通过（2026-12-14）|
|H3 账号工具|login_devices、log_table、my_reply、subscription、subscription_detail、fans_medal、space_setting|新建 `AccountTools.kt`、`AccountToolsApi.kt`|完成，CI 通过（2026-12-14）|
|H4 私信设置|whisper_settings、whisper_link_setting、whisper_secondary|新建 `WhisperExtras.kt`、`WhisperExtrasApi.kt`|完成，CI 通过（2026-12-14）|
|H5 空间补充二|member_audio、member_cheese、member_comic、member_guard、member_upower_rank、member_video_web|新建 `SpaceExtras.kt`、`SpaceExtrasApi.kt`|完成，CI 通过（2026-12-14）|
|I1 发弹幕|video/send_danmaku：字号、位置、颜色，确认后发送并即时显示|新建 `DanmakuSend.kt`、`DanmakuSendApi.kt`|完成，CI 通过（2026-12-14）|
|I2 直播发言|live_room/send_danmaku、live_emote、live_dm_block|新建 `LiveChat.kt`、`LiveChatApi.kt`|完成，CI 通过（2026-12-14）|
|I3 发评论|video/reply_new、emote：评论框、楼中楼回复、表情面板|新建 `ReplyPost.kt`、`ReplyPostApi.kt`、`Emote.kt`|完成，CI 通过（2026-12-14）|
|I4 视频操作|video/pay_coins、video/note、pgc_review/post|新建 `VideoActions.kt`、`VideoActionsApi.kt`|完成，CI 通过（2026-12-14）|
|I5 发动态|dynamics_create、_reserve、_vote、_mention、_repost、_select_topic|新建 `DynamicCreate.kt`、`DynamicCreateApi.kt`|完成，CI 通过（2026-12-14）|
|J1 音频与音乐|audio、music、music/video；后台播放服务|新建 `Audio.kt`、`AudioApi.kt`、`Music.kt`|已接入（2026-12-15）|
|J2 网页与分享|webview、save_panel、contact、share、bubble|新建 `WebPage.kt`、`SavePanel.kt`、`Contact.kt`、`ContactApi.kt`、`Bubble.kt`、`BubbleApi.kt`|已接入（2026-12-15）|
|J3 设置搜索与综合搜索|settings_search、search_panel/all|新建 `SettingsSearch.kt`、`SearchAll.kt`、`SearchAllApi.kt`|已接入（2026-12-15）|
|J4 备份与投屏|webdav、dlna|新建 `WebDav.kt`、`WebDavApi.kt`、`Dlna.kt`、`DlnaApi.kt`|已接入（2026-12-15）|
|J5 插入内容、赛事、片段提交|video/reply_search_item、match_info、video/post_panel|新建 `ReplySearch.kt`、`ReplySearchApi.kt`、`MatchInfo.kt`、`MatchInfoApi.kt`、`SponsorSubmit.kt`|已接入（2026-12-15）|
|F 其余功能|按 PARITY.md 剩下的“待做”：whisper_block（只有 App gRPC 接口）、member_shop（需签名商城接口）|按页面新建文件|待做|

更新本表时只改自己模块那一行。

路由统一由整合会话加到 `MainActivity.kt` 的 `App()`：模块会话只交出“路由前缀 + 要调用的 Composable”，不直接改 `App()`。接口函数照 `SeasonApi.kt` 写成 `internal fun Bili.xxx()` 放在各自的 `*Api.kt`，避免多人同时改 `Bili.kt`。原版 Flutter 代码在本 fork 的 `main` 分支，接口和字段以 `lib/http/*.dart`、`lib/pages/**` 为准。

## 已知风险（2026-12-14 这一轮）

- W1–W4 在 GitHub Actions（`.github/workflows/native-android.yml`）上编译通过，73 项单元测试全过（含 6 个宽屏测试；第一批功能后为 100 项）。还没有在平板、折叠屏和手机横屏真机上看过。
- CI 共享机器较慢，UI 测试等待统一用 `TestTimeouts.kt` 的 `UI_WAIT`（30 秒，条件满足即返回）。新写测试请用它，不要写固定的几秒。
- 新增的宽屏测试 `WideVideoTest.kt`、`WideLiveTest.kt`、`WideListsTest.kt`、`WideHomeTest.kt` 用 `w1280dp-h800dp-land`，依赖首页“直播”标签、侧边栏“我的”和“消息中心”按钮的文字。
- 视频页和剧集页用 `movableContentOf` 在两种布局间移动播放器，旋转时不重建 ExoPlayer。真机上若有问题，可退回普通分支（代价是旋转时播放器重建）。
- 消息中心和在线收藏的选中项用 `remember` 保存，只在 Activity 不重建时保留。

## 已知风险（2026-12-14 第一批功能 F1–F4）

- CI 编译通过，100 项单元测试全过（新增专栏 8、评论 6、用户空间 5、弹幕屏蔽 8）。所有接口只用合成 JSON 测过，没有连线上服务。
- 专栏：`/x/article/view` 已按原版加 WBI 签名（`Bili.api()` 里的 `ARTICLE_SIGNED_PATHS`）。只走 opus 段落、ops 与 HTML 正文，原版跟随跳转到 opus 详情，少数纯 opus 专栏可能只显示摘要。图片只放行 hdslb.com、biliimg.com、bilibili.com。
- 评论：先用游标接口 `/x/v2/reply/main`，被拒时退回页码接口 `/x/v2/reply`。对话（原版走 gRPC）、点赞、发评论、表情图片都没做。动态页还没接评论，调用方式是 `ReplyList(comment_id, comment_type, open)`。
- 用户空间：`acc/info` 与 `arc/search` 不带 Origin/Referer，游客可能被 -352 拒，届时投稿显示重试、资料只显示卡片数据。合集、系列、收藏用的是网页接口，原版用 App 接口。
- 弹幕屏蔽：按 UID 屏蔽假定弹幕里的发送者字段是 UID 的 CRC32 十六进制；有规则时弹幕行位按过滤后的列表排，规则变化瞬间弹幕会空一下。
- `SignedEntryTest.logoutThenQrLoginThroughLauncher` 在 CI 上偶发超时（扫码轮询时序），重跑通过，与本批改动无关。
- `Bili.kt` 里旧的 `comments()`、`submissions()` 已无调用，可在下次改 `Bili.kt` 时删掉。

## 第二至第五批的决定与风险（2026-12-14 至 12-15）

- **写操作**：所有发评论、发弹幕、投币、关注、发动态、私信分享等都先弹 `ConfirmWrite`，确认后只发一次，失败不自动重试。评论框和“回复”只在登录后出现，未登录时评论列表保持原高度。
- **接口**：原版走 App gRPC 的功能（音频、私信发送、评论插入内容搜索、消息屏蔽词）一律改用网页接口；做不到的（whisper_block）留待做。所有新接口只用合成 JSON 测过。
- **报错文案**：`AccountApi` 失败统一显示“请求未完成（错误码）”，没有透传服务端提示，多个模块的测试依赖这个前缀。以后要透传时保留前缀。
- **空降助手**：默认关闭，提交片段只发给 bsbsb.top 并在确认框里写明；提交者 ID 只在本机生成和使用，不进 WebDAV 备份。
- **WebDAV**：只允许 https，密码只存本机 prefs；备份不含账号、Cookie、Token、WebDAV 自身配置。格式与原版不同，不能互通。
- **投屏**：只和私有 IPv4 地址通信，游客取电视端地址，未在真机和电视上验证；清单新增 `CHANGE_WIFI_MULTICAST_STATE`。
- **音频后台播放**：清单注册了 `AudioPlaybackService`（mediaPlayback 前台服务）。Media3 服务的回调写法和后台播放都需要真机确认。
- **链接打开方式**：`App()` 的 `open` 对 https 链接先找原生页（含新加的音频、音乐、赛事链接）；其余 bilibili.com 页面交给系统浏览器（保留用户在浏览器里的登录），其他网站进内置浏览器。内置浏览器不注入账号 Cookie、无 JS 桥，所以需要登录的 B 站网页（课程、充电、商城）仍走系统浏览器，这一点与原版不同。
- **评论存图**：长按评论保存为图片（原版的“保存评论”），动态在“更多”菜单里。
- **CI**：单元测试失败会自动重跑一次，并把首轮失败写进日志；几项 UI 测试（扫码登录、宽屏搜索、画中画、话题页、私信二维码、笔记阅读）在共享机器上偶发超时，重跑通过。
- **视频标签**：简介下显示标签，BGM 进音乐页、话题进话题页，其余打开 `search:<关键词>` 搜索（不写入搜索历史）。游客请求被风控拒绝时整行不显示。
- **仍待做**：whisper_block、member_shop；番剧简介的标签；全部页面的平板、折叠屏和横屏真机对照。

## 验证

每次推到 native-android 会自动跑 GitHub Actions 的“Native Android build check”（assembleDebug + 单元测试，失败的编译错误和测试会标在提交上）。本地需要 JDK 21、Android SDK 35：

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

宽屏改动另需在平板或可折叠设备、手机横屏和分屏下各看一次，确认旋转后状态不丢、返回键行为不变。
