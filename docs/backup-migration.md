# 本地与 WebDAV 备份、迁移、恢复

开发基线 `bd43f99a41093ff3f556df961394cd7ddaabe96e`。归档协议固定于 `bggRGjQaUbCoE/PiliPlus@cc14046fe1af6a1722e3929fa44e835d1a82ef5e` 的 `lib/utils/config_archive.dart`、`storage_key.dart`、`storage_pref.dart`、`font_utils.dart`、`lib/pages/my_reply/view.dart` 与 `lib/pages/webdav/webdav.dart`。

## 使用与隐私

从「我的 → 设置 → WebDAV 备份」进入。可在离线状态使用系统文件选择器。只使用这次选择获得的授权。取消不会写入。保存时请选新文件，所有导出文件均为明文。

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
- 默认合并，匹配的记录以备份为准。覆盖只替换勾选分类。预览会显示原数量及预计结果。恢复时复查所选数据，过期预览须重新导入。恢复后可在本页「撤销上次恢复」，再次确认时复查恢复结果，避免抹掉新内容。撤销快照只存内存，切换账号、重建或离开页面后失效。部分设置需要重启生效。

## 中断恢复协议

1. 在 Library 监视器与 MyReplies 锁内校验预览。仅收集将改动的偏好键，保留各自原类型与空缺状态。先用独立 SQLite 事务把旧值写到 restore_data 的 UNDO 槽。失败时不会启动实际恢复。
2. 使用同一连接的 BEGIN IMMEDIATE 事务写入所选资料库和 FONT 槽，逐文件同步提交偏好，同步 shared_prefs 目录，再在同一事务内删除 UNDO 并提交。字体以 256 KiB 分块存入应用私有数据库，缓存文件仅用于创建 Typeface。
3. 提交前异常或重启时，未提交的 SQLite 写入回滚，UNDO 仍存在。按日志恢复所触及键的旧值并同步后才清除日志。回滚再次中断可重复执行。事务提交成功则新数据和清除 UNDO 同时生效。
4. 既有数据库在 PiliApp 启动时先检查恢复，再启动账号与离线服务及首页。恢复失败时保留日志并显示重试。异常存储、文件系统未兑现同步语义、并发的其他偏好写入及真实掉电仍需设备验证。本协议不承诺多进程事务隔离。

## WebDAV

HTTPS，目录为配置路径下的 PiliPlus。原生文件为 piliplus_native_phone.json 或 piliplus_native_pad.json，上游设置为 piliplus_settings_phone.json 或 piliplus_settings_pad.json。下载与预览不发起远程写入。确认上传后 MKCOL、条件 PUT、GET 回读校验。PROPFIND 只采用目标文件返回成功的属性。新建使用 If-None-Match，现有强 ETag 使用 If-Match，缺少强标签时重新检查元数据并使用 If-Unmodified-Since 或存在性约束。没有强标签时仍可能发生同秒并发覆盖。写后断网、服务不支持条件请求或回读失败时请独立核对远端，应用不会先删后传。

## 并存迁移与串行集成

旧调试版 0.2.0、0.3.0 的签名 SHA-256 均为 `9afbad5f6da6d3488b4ca31a4fe17b535b925c90b3c2d614c3018a83eb77f169`。本次固定基线的 0.5.0 调试 APK 为 `0563e29a4fb3107a12e061f1064f44195ccf3db0c79a08ce2718d15bd6171096`。不能覆盖安装。保留旧应用，使用 `-PsideBySide=true` 构建的不同包名，手动选择旧应用已导出的兼容文件。不会读取其他应用私有数据。旧应用没有可用导出文件的情形尚未验证。

按 bundle 历史顺序串行 cherry-pick。共享接线为 Library 的受锁访问、AccountTools 的本机评论编码、FeedFilters 的资料库分区、MainActivity 的启动检查和 SettingsTheme 的字体应用。若评论模块改为按 UID 存储，务必同步修改评论的读取、日志键白名单、写入目标和预览文案。其余模块无需改路由或构建配置。

```sh
flock /tmp/piliplus-gradle-build.lock ./gradlew --max-workers=1 --no-parallel -PsideBySide=true :app:testDebugUnitTest \
  --tests '*BackupMigrationTest' --tests '*BackupArchiveTest' --tests '*BackupRecoveryTest' \
  --tests '*BackupEntryTest' --tests '*BackupStartupEntryTest' --tests '*BackupDavProtocolTest' \
  --tests '*WebDavBackupTest' --tests '*WebDavDlnaEntryTest'
```

使用合成 ZIP、原生 JSON、SQLite 关闭重开、Robolectric API 35 文件选择器回调和 OkHttp 拦截器。尚需验收生产 WebDAV、真实文件提供器、账号隔离、两个 ARM 架构真机上的并存安装、系统强杀与物理断电。全量构建和回归由串行集成方统一执行。
