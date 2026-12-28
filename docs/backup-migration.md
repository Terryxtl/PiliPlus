# 本地与 WebDAV 备份、迁移、恢复

基线 `fab79e7a5354033fd084c132d2102c0c34b7762c`，上游 `cc14046fe1af6a1722e3929fa44e835d1a82ef5e`。使用已有的「我的 → 设置 → WebDAV 备份」入口，可在此离线操作。没有新增存储权限。系统文件选择器仅按次授权，取消不写入。导出时请选择新文件。文件内容为明文，导入前请核实来源。

## 文件

- 原生导出为 `piliplus_native_phone.json` 或 `piliplus_native_pad.json`。v2 用 SHA-256 检测 UTF-8 payload 损坏，payload 是原生 v1 JSON，直接读取旧版时显示无校验和提示。校验和不提供来源认证。文件上限 16 MiB。
- 上游设置参照 `lib/utils/storage.dart` 和 `lib/pages/webdav/webdav.dart`。本地文件 `setting_phone.json`、`setting_pad.json`，云端 `PiliPlus/piliplus_settings_phone.json`、`PiliPlus/piliplus_settings_pad.json`。顶层包含 setting 和 video 两个对象。仅迁移 BackupMigration.kt 明列的字段，主题枚举顺序转换，画质折算到支持的档位，播放模式只映射暂停和顺序。上游导入会清空原设置，请先备份其余设置和 WebDAV 配置。
- 上游归档参照 `lib/utils/config_archive.dart` 的 data_archive。支持主版本 1，次版本更新时提示。仅迁移 setting.json 和 search.json，ZIP 压缩、解压各限 64 MiB，单个 JSON 限 16 MiB。不支持多卷、带注释或 ZIP64 归档。跳过账号、黑名单、评论、字体。原生版兼容 ZIP 导出也只写入支持的项目与 meta.json。
- 不收集账号、口令、Cookie、WebDAV 配置、SponsorBlock 用户标识、离线文件和文件授权。资料库可能含个人信息，可取消选择各分类。原生备份按 AppSettings 字段定义校验设置的类型、范围、选项和导航顺序。独立模块的偏好仍按已知键与类型表迁移。上游兼容格式仅保存有明确对应关系的字段。

## 恢复语义与边界

- 资料库只读写当前 UID 的分区，游客使用原有分区。切换账号后请重新预览。多个账号使用 WebDAV 时请分别指定目录。
- 设置由设备共享。原生备份包含本机弹幕过滤选项，排除账号的推荐反馈、作者屏蔽和云端弹幕规则。

- 默认合并。相同 ID 或键以备份为准，保留本机独有项。覆盖只替换所选分类，未选和未知分类保持原样。上游覆盖仅在有映射的设置组重置可迁移键。搜索历史均保留最新 30 条。预览计算操作前后数量，提交前复查本机数据，发生变化需重新预览。
- SQLite 使用独占本进程 Library 监视器的事务。偏好写入检查 commit 结果，失败时按相反顺序恢复触及的设置并回滚 SQLite。跨 SQLite 与 SharedPreferences 无法保证被系统强杀或断电时的原子性。并发的其他偏好写入不受 Library 锁约束。恢复后重新启动应用使内存缓存生效。
- 云端上传先预览，再确认、建目录、条件 PUT、GET 回读核对。新建使用 If-None-Match，已有强 ETag 使用 If-Match。服务不提供强 ETag 时只能重查元数据。服务端不支持条件请求、写后断线或文件提供器中断时，远端或文档的最终状态需另行核实。应用不会删除远端原件后再上传。

## 串行集成与验证

按 bundle 历史顺序 cherry-pick。共享文件只有 Library.kt 中的 backupTransaction 方法。若与资料库改动冲突，保留相同连接和同步锁约束。WebDav.kt 直接复用已有 WebDavPage 路由。未改设置、账号、播放器核心或构建配置。

```sh
./gradlew --max-workers=1 --no-parallel :app:testDebugUnitTest \
  --tests '*BackupMigrationTest' --tests '*BackupEntryTest' \
  --tests '*WebDavBackupTest' --tests '*WebDavDlnaEntryTest'
```

SDK 35、JDK 21、Robolectric 4.14.1。模拟 WebDAV、合成 JSON/ZIP 和内存数据库，不接触真实用户数据。仍需由集成验收人核对旧 APK 包名、版本和证书后在一次性设备测试升级，并完成真机文件提供器、生产 WebDAV、全量回归及双 ARM 包验收。
