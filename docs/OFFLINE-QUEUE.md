# 离线缓存和播放列表

本轮从 Terryxtl/PiliPlus native-android 的 bd43f99a41093ff3f556df961394cd7ddaabe96e 开发。固定上游为 bggRGjQaUbCoE/PiliPlus 的 cc14046fe1af6a1722e3929fa44e835d1a82ef5e。对照 lib/pages/video/download_panel、lib/pages/download、lib/services/download、lib/pages/video/medialist、lib/http/api.dart、lib/http/search.dart 和 lib/models/common/video/audio_quality.dart。

## 从应用操作

- 在投稿简介点“缓存”，选择 MP4、DASH 或仅音频、画质、音轨、字幕、弹幕和分 P。DASH 可以指定 AVC、HEVC、AV1。音轨可选普通 AAC、杜比 30250/30255 或无损 30251。高级格式还需要设备解码支持。服务未提供指定格式时明确失败。更换格式需先删除同一分集的现有任务。
- 在“番剧 → 剧集详情 → 缓存剧集”或“我的 → 在线收藏 → 课堂 → 缓存课程”重新查询离线许可。只有授权目录里的分集可加入队列。当前分集不符合条件时，不预选其他分集。课程在线链接沿用官方网页。
- “我的 → 离线缓存 → 正在缓存”支持单项和多选、反选、全部暂停、继续、重试、清除断点和删除。默认只用 Wi-Fi。Android 13 及以上可在列表底部按需申请进度通知权限。传输由应用内单个串行工作器执行，Android dataSync 前台服务显示通知，支持批量暂停、继续、重试失败项和点按打开队列。通知权限被拒时仍能在页面操作。系统不允许启动后台服务时回到前台继续。任务用完系统时间配额后暂停。服务重建时恢复本账号队列，用户强制停止或系统没有重启服务时要重新打开应用。
- 断网或切换网络时中止当前请求。重试或恢复都再次核对授权。连接失败、超时、DNS 故障和 HTTP 500/502/503/504 最多自动重试三次，间隔 5/10/20 秒。授权拒绝、存储、响应和格式问题需要人工处理。没有强 ETag 或服务器不支持 Range 时从头获取对应轨道。
- 在“已缓存”按标题、分集或 BV 搜索，点单项播放或“播放全部”。播放列表可倒序和切集。字幕和弹幕使用本地数据。分段 MP4 在同一条时间线上播放。已缓存的投稿可按进度切换在线和离线，番剧可从缓存切换到原剧集。分享只传公开视频页链接。
- 在“我的 → 在线稍后再看”或“我的 → 在线收藏 → 视频 → 收藏夹”点“同步播放列表”。按已提交搜索、当前排序、标签或搜索范围逐页读取，去重并跳过非投稿。仅在用户确认后替换当前账号的本机播放列表，可直接开始播放。取消、失败或换号不会写入半份列表。重复分页或超过 500 页时停止。重新同步需再次手动选择，未向云端写入。
- 在投稿简介加入本机播放列表，也可从本机收藏与稍后再看选择“播放全部”。列表支持倒序、移除非当前项、分享和继续播放。关闭恢复或开启无痕时不读取或写入上次所在分 P。播放模式包括播完暂停、顺序播放、单个循环、列表循环和自动连播。离线只提供前四项。

## 授权和存储

- 游客沿用原 offline 目录。登录后的索引、断点、媒体和进度在本账号的 offline-MID 目录中，云端同步使用已有的 video-playlist-MID。换号停止旧请求。注销不会删除已保存的文件，需回到原账号管理。登录状态无法恢复时不会将账号内容移交游客。
- 投稿要求 rights.download 明确为 1，剧集要求季级明确的观看和下载授权及对应的可用分集，课程还要求分集明确的下载许可。付费、试看、会员限制、地区限制、加密和 DRM 标记会阻断传输。授权接口缺字段时不推断许可。真实生产接口若未返回上述字段，页面可能不提供任何可缓存分集。
- 会话只用于当前账号的第一方授权和元数据请求，不发给媒体 CDN 或字幕地址。下载传输绑定同一网络，拒绝重定向，只接受 HTTPS 的 bilivideo.com 子域。索引不保存凭据和签名地址。
- MP4 最多 256 段，分段逐一检查顺序、大小和时长。DASH 没有声明长度时用 HEAD 复核。强 ETag、来源路径和长度共同约束续传。Media3 检查每段容器、轨道、样本和加密状态，分轨还核对实际 MIME。无效文件不会标记完成。
- 字幕最多 8 轨、总计 4 MB，弹幕按六分钟请求，最多 240 段、4 万条、6 MB。只保留解析后的数据。缺 BV 号的分集无法请求字幕。服务关闭弹幕时不尝试其他来源。

## 专项复现

JDK 21、SDK 35、Gradle 8.11.1、Robolectric 4.14.1。单个工作器串行执行，依赖预置时可加 --offline。共享环境统一使用构建锁。

```sh
flock /tmp/piliplus-gradle-build.lock gradle --max-workers=1 --no-parallel \
  -Pkotlin.compiler.execution.strategy=in-process :app:testDebugUnitTest \
  --tests '*OfflineTest' --tests '*OfflineEntryTest' --tests '*OfflineWaveTest' \
  --tests '*OfflineWaveEntryTest' --tests '*VideoPlaylistTest' --tests '*SeasonEntryTest' --tests '*ManageUiTest'
```

所有账号、接口和 CDN 流量均用合成测试替身。四个新增短样本为纯色视频和静音音轨，可在 app/src/test/resources/player 下生成。

```sh
ffmpeg -v error -f lavfi -i color=blue:s=64x64:r=2 -t 1 -threads 1 -c:v libx265 -x265-params 'pools=none:frame-threads=1:log-level=error' -tag:v hvc1 verify-hevc.mp4
ffmpeg -v error -f lavfi -i color=green:s=64x64:r=2 -t 1 -threads 1 -c:v libaom-av1 -cpu-used 8 verify-av1.mp4
for codec in flac eac3; do
  ffmpeg -v error -f lavfi -i 'anullsrc=r=48000:cl=stereo' -t 0.2 -threads 1 -c:a "$codec" -strict -2 "verify-$codec.mp4"
done
```

## 集成与待验

在指定基线从 offline.bundle 导入 offline-wave2，按 commits.txt 顺序 cherry-pick，或使用同源 offline.mbox。共享接线提交只涉及 LaterManage.kt、FavManage.kt、FavExtras.kt、Season.kt、Player.kt、MainActivity.kt 和 AndroidManifest.xml。保留其他模块修改。合并时检查 MainActivity 的账号分区、通知路由、watchDownloads 和 offline getter，播放器的 cachedDm、离线进度归属以及剧集面板的 open 参数。保持服务不导出并声明 dataSync 权限。没有新增依赖、ABI、签名或工作流变更。

仍待验证生产授权字段和可用性、真实账号、Android 系统回收与超时、厂商后台策略、双 ARM 真机播放及高级轨道硬件解码。未实现付费、加密和 DRM 离线许可，未做云端反向写入、跨应用导入导出、开机自动恢复、所有手势和视觉细节对齐。课程入口限收藏中的课堂。集成者需执行标准干净构建及集成回归。
