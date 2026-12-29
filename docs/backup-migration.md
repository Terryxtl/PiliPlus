# 本地与 WebDAV 备份、迁移、恢复

第三轮开发基线 `9ac59fb1f777fd0b5cc0f60a85affaec49ac2c6a`。归档协议固定于 `bggRGjQaUbCoE/PiliPlus@cc14046fe1af6a1722e3929fa44e835d1a82ef5e` 的 `lib/utils/config_archive.dart`、`storage_key.dart`、`storage_pref.dart`、`font_utils.dart`、`lib/pages/my_reply/view.dart` 与 `lib/pages/webdav/webdav.dart`。

## 使用与隐私

从「我的 → 设置 → WebDAV 备份」进入。可在离线状态使用系统文件选择器。只使用这次选择获得的授权。取消不会写入。保存时请选新文件，所有导出文件均为明文。写入后按字节回读校验。如果文件提供器拒绝回读，请重新导入预览并保留原件。如果回读不一致，请改用新文件。应用不会删除或自动覆盖失败的目标，也不会向第三方开放私有目录。

「选择备份内容」对本地文件和云端生效。默认导出设置和资料库。黑名单、评论和字体需另行勾选。账号、Cookie、密码、WebDAV 配置、SponsorBlock 用户标识、离线媒体及文件授权不迁移。该功能无法识别用户在评论、关键词或条目标题中自行输入的秘密，请先检查内容。只导入可信文件。

| 数据 | 对应文件 | 行为与边界 |
| --- | --- | --- |
| 设置 | setting.json | 仅转换已核对的字段。主题顺序、画质、五种播放模式单独转换。保留上游 textScale 和 subtitleBgOpaticy 原键及 Dart 浮点类型。上游应用恢复此文件会清空原设置，请先单独备份。 |
| 搜索 | search.json | 当前 UID 或游客资料库，按原顺序保留前 30 个不同词条。 |
| 黑名单 | blacklist.json | 仅迁移正整数 UID，按当前资料库写入本地推荐屏蔽，不调用站内拉黑。合并时保留已有显示名。 |
| 评论 | reply.json | 转换 ReplyInfo 的 id、oid、type、root、ctime 和 content.message，保留 64 位编号精度。按评论 ID 去重合并，最多保留最新 500 条。仅写入「我的评论」的本机公共记录，不发布评论。富文本、图片、子回复、作者及追踪信息不迁移。 |
| 字体 | customFont.otf | 只迁移有使用和传输授权的 TTF、OTF、TTC 首个字面。检查表目录与 Android 字体加载结果，使用独立固定文件名，不使用外部路径。应用到 Material 3 主题，可在备份页恢复系统字体。向上游导出时附带含 appFont 的 setting.json，若仅导出字体，仍会触发上游设置清空。 |

- 原生 v2 的 JSON 文件携带 SHA-256 校验和。校验和用于发现损坏，不能确认来源。兼容旧版 v1。可选数据通过 payload 扩展字段保存。文件上限 16 MiB，原生格式中的字体限制为 11 MiB，含其余数据后仍受文件上限约束。更大字体请使用 ZIP。
- 上游 data_archive ZIP 仅接受主版本 1。压缩和解压均限 64 MiB，每个已知文件限 16 MiB。不支持多卷、带注释或 ZIP64。忽略账号文件和未支持的条目。原生 ZIP 不会写入 account.json。
- 默认合并，匹配的记录以备份为准。覆盖只替换勾选分类。预览会显示原数量及预计结果。「查看设置变更」按新增、更新、重置列出设置名称，隐藏实际值。恢复时复查所选数据，过期预览须重新导入。恢复后可在本页「撤销上次恢复」，再次确认时复查恢复结果，避免抹掉新内容。撤销快照只存内存，切换账号、重建或离开页面后失效。弹幕屏蔽规则和最低权重会在提交或撤销后刷新。部分设置仍需重启生效。

### 跨版本设置

- 上游设置可双向迁移全屏方向、底部进度条、手势、字幕拖动、临时偏好开关、键盘控制等 13 个播放选项。全屏方向和进度条按上游枚举顺序保存，无法识别的编号在覆盖时保留本机值。临时调节的音轨等不会作为默认设置写入备份。

- 旧版只记录 appRcmd、autoNext 或 videoListCycle 时，合并会移除遮盖旧值的新版键。独立的本机播放顺序不受此转换影响。
- 上游设置使用实际存储键，包括 alwaysExapndIntroPanel、exapndIntroPanelH、hideSearchBar、hideTabBar、sliderOffset 和 strokeWidth。主评论排序的最热、最新编号与原生相反。楼中楼排序沿用上游的时间 0、热度 1，独立于主评论。楼中楼折叠层数和复制简介过滤开关也随设置迁移。精选、超出本机选项范围的音质或重试次数、无法精确表示的非整数尺寸会跳过并保留本机值。解码格式列表只取首个支持项，向上游导出单项列表。移动网络独立偏好不转换。导入音质不会启用 DASH、授予权限或更改账号。
- 原生自动侧栏、自动卡片宽度和默认音质没有直接对应的值，在上游格式中省略。上游设置导出可能丢失信息，完整保存本机设置时请用原生格式。

## 中断恢复协议

1. 在 Library 监视器与 MyReplies 锁内校验预览。仅收集将改动的偏好键，保留各自原类型与空缺状态。先用独立 SQLite 事务把旧值写到 restore_data 的 UNDO 槽。失败时不会启动实际恢复。
2. 使用同一连接的 BEGIN IMMEDIATE 事务写入所选资料库和 FONT 槽，逐文件同步提交偏好，同步 shared_prefs 目录，再在同一事务内删除 UNDO 并提交。字体以 256 KiB 分块存入应用私有数据库，缓存文件仅用于创建 Typeface。
3. 提交前异常或重启时，未提交的 SQLite 写入回滚，UNDO 仍存在。按日志恢复所触及键的旧值并同步后才清除日志。回滚再次中断可重复执行。事务提交成功则新数据和清除 UNDO 同时生效。
4. 既有数据库在 PiliApp 启动时先检查恢复，再启动账号与离线服务及首页。恢复失败时保留日志并显示重试。异常存储、文件系统未兑现同步语义、并发的其他偏好写入及真实掉电仍需设备验证。本协议不承诺多进程事务隔离。

## WebDAV

HTTPS，目录为配置路径下的 PiliPlus。原生文件为 piliplus_native_phone.json 或 piliplus_native_pad.json，上游设置为 piliplus_settings_phone.json 或 piliplus_settings_pad.json。下载与预览不发起远程写入。确认上传后 MKCOL、条件 PUT、GET 回读校验。PROPFIND 只采用目标文件返回成功的属性。新建使用 If-None-Match，现有强 ETag 使用 If-Match，缺少强标签时重新检查元数据并使用 If-Unmodified-Since，确认页会提示同秒覆盖风险。两种校验依据都没有时，拒绝覆盖。收到 412 时请重新预览。无法强制服务端遵守条件请求。

下载过程中断时，只有强 ETag 和总长度均可用，且原始响应未压缩，才尝试一次带 If-Match 的 Range 请求。必须返回 206、相同 ETag、精确匹配的 Content-Range 与长度。残片只存内存，进程退出后需重新下载。

上传不会自动重发或先删后传。发出 PUT 前，本机 SQLite 的 pending_upload 表记下目标摘要、随机记录号和内容摘要。目标包含资料库分区、WebDAV 用户名和最终文件 URL，不含密码。断线、进程退出或写后回读失败时，重新进入相同路径、账号和格式，选择「核对上次上传」。此操作只发 GET，不重新上传。内容一致时清除记录，内容不同时保留记录并阻止继续覆盖。确认「忽略记录」只清除本机核对依据，云端文件保持原样。记录不会进入任何导出文件。

## 并存迁移与串行集成

旧调试版 0.2.0、0.3.0 的签名 SHA-256 均为 `9afbad5f6da6d3488b4ca31a4fe17b535b925c90b3c2d614c3018a83eb77f169`。本次固定基线的 0.5.0 调试 APK 为 `0563e29a4fb3107a12e061f1064f44195ccf3db0c79a08ce2718d15bd6171096`。不能覆盖安装。保留旧应用，使用 `-PsideBySide=true` 构建的不同包名，手动选择旧应用已导出的兼容文件。不会读取其他应用私有数据。这两份旧包的 DEX 静态核查未找到原生导出入口或格式标记。无法据此获取其沙盒数据，请勿为迁移卸载旧应用。新构建的签名需另行核实。

按 bundle 历史顺序串行 cherry-pick。本轮共享文件 DanmakuBlock.kt 只增加 reloadAfterRestore。此前的共享接线为 Library 的受锁访问、AccountTools 的本机评论编码、FeedFilters 的资料库分区、MainActivity 的启动检查和 SettingsTheme 的字体应用。若评论模块改为按 UID 存储，务必同步修改评论的读取、日志键白名单、写入目标和预览文案。其余模块无需改路由或构建配置。

```sh
flock /tmp/piliplus-gradle-build.lock ./gradlew --max-workers=1 --no-parallel -PsideBySide=true :app:testDebugUnitTest \
  --tests '*Backup*Test' --tests '*WebDavDlnaEntryTest'
```

使用合成 ZIP、原生 JSON、SQLite 关闭重开、Robolectric API 35 文件选择器回调和 OkHttp 拦截器。尚需验收生产 WebDAV、真实文件提供器、账号隔离、两个 ARM 架构真机上的并存安装、系统强杀与物理断电。全量构建和回归由串行集成方统一执行。
