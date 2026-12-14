# 播放器移植记录

对照基线为 `cc14046fe1af6a1722e3929fa44e835d1a82ef5e` 的 `lib/pages/video/controller.dart`、`lib/http/video.dart`、`lib/models_new/video/video_play_info/subtitle.dart` 和 `lib/models/common/video/audio_quality.dart`。当前只处理公开投稿和系统选择器授权的本地文件。

## 0.3.0 实现与限制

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

## 0.3.0 公网抽样

2026-12-14 从云端代理以游客身份访问 BV17x411w7KC 首 P，CID 为 279786。普通流响应代码 16，字幕目录无可选项。视频 CDN 返回 HTTP 206，前 524288 字节用 FFmpeg 解码到 1000000 微秒。另一次分轨请求只返回画质 16 和音频档位 30216，音频 CDN 返回 HTTP 206，前 524288 字节解码到 1000000 微秒。视频分轨 CDN 返回 HTTP 403，停止该路径，未验证公网合流。没有将临时媒体、签名地址或账号凭据保存到仓库。此次抽样不证明整片播放、首帧耗时或切换不同清晰度的公网表现。

## 0.3.1 播放控制与画中画

对照固定上游的 [手势处理](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/plugin/pl_player/view/view.dart)、[播放控制](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/plugin/pl_player/controller.dart) 和 [Android 画中画生命周期](https://developer.android.com/develop/ui/views/picture-in-picture)。上一节的公网抽样来自恢复记录，本次接力只用合成媒体和模拟接口。

- 打开投稿或本地文件，点视频空白区域隐藏 Media3 控件。左右双击按 10 秒跳转，限制在可跳转范围内。长按播放中的视频，临时速度为当前倍速的两倍，限制在 2× 到 4× 之间，松开恢复。左侧竖滑调窗口亮度，右侧只调播放器音量。横滑松手提交进度。播放暂停后不再强制亮屏。
- Android 8 及以上且设备支持时，点“画中画”进入系统小窗。无痕模式隐藏入口。保留原播放器和字幕，隐藏标题、简介、操作栏、手势层和弹幕。展开回到原有全屏或详情布局。小窗可见时保持原播放状态，完全退到后台时暂停并释放媒体会话，返回后由用户继续。没有自动进小窗或纯音频后台服务。
- 前台会话仅允许受信任或同 UID 的控制器读取媒体信息和时间轴、播放、暂停与跳转。倍速、循环和媒体源仍由播放器页面管理。
- 真机复核时需在两种 ARM 设备分别检查系统画中画权限拒绝、视频比例、进出小窗及关闭、耳机按键、锁屏、旋转、字幕遮挡和音画同步。Robolectric 没有真实系统浮窗，入口测试会在点击画中画后手工派发模式切换回调。
