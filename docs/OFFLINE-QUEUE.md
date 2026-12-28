# 离线缓存与本机播放列表

以 Terryxtl/PiliPlus native-android 的 fab79e7a5354033fd084c132d2102c0c34b7762c 为起点，对照 bggRGjQaUbCoE/PiliPlus 的 cc14046fe1af6a1722e3929fa44e835d1a82ef5e。主要参考 lib/pages/video/download_panel、lib/pages/download、lib/services/download、lib/pages/video/medialist、lib/pages/video/introduction/ugc/controller.dart 和 lib/plugin/pl_player/models/play_repeat.dart。

## 从应用进入

- 在投稿简介点“缓存”。可选单文件 MP4、分开的 DASH 视频与音频、仅音频。选择画质、音质、是否缓存字幕以及分 P。已添加的分 P 不会重复入队。切换质量需先删除已有任务。
- 在“我的 → 离线缓存”按视频、分 P 或 BV 号筛选。正在缓存页支持全部暂停、全部继续、多选、反选、清除断点重新缓存和确认删除。默认只用 Wi-Fi。进程退出后要再次打开应用才会继续。
- 在已缓存页播放单项或播放全部。在离线播放列表里倒序或切集。点“离线字幕”选择已保存的字幕。分享只传公开视频页面链接。播放控制栏末尾的“切换在线”和“切换离线”按当前分 P 和进度打开目标播放器。离线播放不会请求在线视频、上传进度或写入在线分享链接以外的媒体地址。
- 在投稿简介右滑操作栏加入本机播放列表，或在本机“我的收藏”“稍后再看”选择“播放全部”。列表支持选择、倒序、移除非当前项、分享和继续播放。列表按账号区分，手动添加会保存，关闭恢复或开启无痕时不记录或读取上次所在分 P。播放位置继续沿用原有游客、本机缓存和已登录用户各自的逻辑。
- 播放模式包含播完暂停、顺序播放、单个循环、列表循环和自动连播。先走分 P，再走当前播放列表或合集。自动连播会在列表末尾尝试相关视频。离线播放仅提供前四项。

## 下载边界

每次开始和恢复都以游客身份复查稿件、分 P 和明确的下载授权。仅允许 HTTPS 白名单上的单文件 MP4 或普通 AVC/AAC 分轨。未声明长度的 DASH 轨道要求 HEAD 能复核长度。校验强 ETag、来源路径、长度、Range 响应和容器内样本，拒绝受限、加密、付费、预览、需要登录或服务风控拒绝的内容。缓存索引只保存任务、轨道长度和进度等元数据。字幕只保存解析后的公开时间轴，最多 8 轨，合计不超过 4 MB。没有公开字幕时仍可播放媒体。清空导入和删除离线任务保持独立。

## 独立复现

用 JDK 21、Android SDK 35、Gradle 8.11.1 和 Robolectric 4.14.1。已有依赖缓存可加 --offline。Robolectric 预置包可用 JAVA_TOOL_OPTIONS 中的 -Drobolectric.dependency.dir 指向包含 android-all-instrumented-15-robolectric-12650502-i7.jar 的目录。

```sh
gradle --max-workers=1 -Pkotlin.compiler.execution.strategy=in-process :app:testDebugUnitTest \
  --tests '*OfflineTest' --tests '*OfflineEntryTest' --tests '*VideoPlaylistTest' \
  --tests '*PlayerEntryTest' --tests '*SteinEntryTest'
```

全部下载请求由合成接口拦截，播放器使用 Media3 测试构建器和仓库的合成素材，Compose 测试从 MainActivity 真实界面进入。可用以下命令从现有合成视频重建本次分片样本。

```sh
cd app/src/test/resources/player
ffmpeg -v error -i 16.mp4 -c copy -movflags +dash+global_sidx offline-frag.mp4
```

## 集成与待验

从基线导入 offline.bundle 的 native-offline 分支，按 commits.txt 顺序在集成分支 cherry-pick。offline.mbox 是同一批提交的另一种导入方式，二者择一。Player.kt 中需保留播放核心分支的新控件、进度与会话逻辑，并合并本模块的模式、前后集、字幕、切源和列表按钮。MainActivity.kt 的 cache 路由使用 CachePlayer，content 路由仍走 LocalPlayer。Personal.kt 只为本机收藏与稍后再看提供 ShelfPlaylist。未变更工作流、签名、ABI 或外部依赖。

本次没有模拟服务端授权成功以访问生产资源。真实账号、生产 API/CDN、后台系统回收、设备解码、双 ARM 真机均待验证。未覆盖付费和 DRM、番剧课程下载、HEVC/AV1、高阶音轨、弹幕和分段下载、跨应用缓存导入导出、后台常驻服务、云端播放列表分页同步或完整手势视觉对齐。保留单个串行下载器。真实服务没有明确下载许可或不支持长度校验时，任务会拒绝或报错。
