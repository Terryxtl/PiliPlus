# 0.3.0 播放器移植记录

对照基线为 `cc14046fe1af6a1722e3929fa44e835d1a82ef5e` 的 `lib/pages/video/controller.dart`、`lib/http/video.dart`、`lib/models_new/video/video_play_info/subtitle.dart` 和 `lib/models/common/video/audio_quality.dart`。当前只处理公开投稿和系统选择器授权的本地文件。

## 实现与限制

- Bili.kt 和 Tracks.kt 读取公开视频信息及实际返回的轨道。只提供可用的 AVC 画质和普通 AAC 音频码率。码率选项不表示不同语言或配音。只返回一条普通流时不能切换。遇到受保护、付费或预览标记会拒绝对应资源，播放器不携带登录会话，也不尝试替换 CDN。
- PlaybackSource.kt 用 Media3 合并分离音视频。多段普通视频通过 ConcatenatingMediaSource2 组成一条时间轴，缺失分段时长时停止加载。更换轨道时原播放器按当前毫秒位置重新准备，可能短暂缓冲。媒体信息包含标题和作者。前台 MediaSession 只接受受信任或同 UID 的控制器，禁用远程设置和替换媒体。无痕模式不启动会话。进入后台暂停并释放会话。
- PlayerControls.kt 点“字幕”才获取目录。支持公开 BCC 字幕、字号、提前或延后、关闭。根据当前位置显示，轮询间隔 80 毫秒，最多三行。本地内嵌字幕使用 Media3 控件。尚未核实真机的多语言轨道、全屏裁剪和触控。
- Player.kt 对实际开始播放的游客视频按分 P 分开保存，授权本地文件只更新现有条目。常规本机播放每 5 秒、暂停、跳转和退出时保存，播完归零。重新打开时在前一笔保存后读取。无痕模式跳过历史和进度。登录后的在线续播仍来自在线历史入口，进度同步需单独开启，详见[账号说明](ACCOUNTS.md)。
- 多 P 提供前后切换、自动连播和单集循环。跨视频播放队列、倒序、画中画、后台服务、站内离线下载和原生直播均未验收。导入文件不代表完成站内离线缓存。

## 可复现验证

```sh
./gradlew :app:testDebugUnitTest --tests '*PlaybackTest' --tests '*PlayerEntryTest'
# 可选，用本机 FFmpeg 重新生成合成测试媒体并完整解码
tools/make-player-fixtures.sh
# 可选，会访问公开服务。查看各步骤的标准输出，任务结束不保证公网播放成功
./gradlew -I tools/guest-probe.gradle :app:testDebugUnitTest --tests '*PlaybackProbe'
```

公开探测默认请求普通流，环境变量 `PILIPLUS_PROBE_DASH=1` 指定分轨请求。仅在有访问权限时使用，遇到访问限制立即停止。

四个六秒测试文件由脚本产生，内容是纯色画面与正弦波。H.264 两个分辨率为 160×90 和 320×180，AAC 两个音调为 440 和 880 Hz。模拟的画质和音轨 ID 仅用来区分菜单选项。FFmpeg 在构建主机上完整解码四份文件。Robolectric API 35 使用 Media3 的测试渲染器，走真实的媒体解封装和时间轴代码，不能验证 Android 硬件解码、音画同步或实际扬声器输出。

## 公网抽样

2026-12-14 从云端代理以游客身份访问 BV17x411w7KC 首 P，CID 为 279786。普通流响应代码 16，字幕目录无可选项。视频 CDN 返回 HTTP 206，前 524288 字节用 FFmpeg 解码到 1000000 微秒。另一次分轨请求只返回画质 16 和音频档位 30216，音频 CDN 返回 HTTP 206，前 524288 字节解码到 1000000 微秒。视频分轨 CDN 返回 HTTP 403，停止该路径，未验证公网合流。没有将临时媒体、签名地址或账号凭据保存到仓库。此次抽样不证明整片播放、首帧耗时或切换不同清晰度的公网表现。
