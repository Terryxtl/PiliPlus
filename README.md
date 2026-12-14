# PiliPlus · 原生 Android 移植中

此分支尚未达到原版功能或视觉对等。详见[逐屏验收矩阵](docs/PARITY.md)和[测试与缺口](docs/VERIFICATION.md)。仅供学习与测试。

2026-12-14 从 [bggRGjQaUbCoE/PiliPlus 的 cc14046](https://github.com/bggRGjQaUbCoE/PiliPlus/tree/cc14046fe1af6a1722e3929fa44e835d1a82ef5e) 开始重写。保留原启动图标、[GPLv3](LICENSE)、[中英文声明与作者致谢](docs/notices/upstream.md)及[上游组件声明](docs/notices)。感谢 guozhigq/pilipala、orz12/PiliPalaX、PiliPlus 作者和所有贡献者。本分支采用 Kotlin、Jetpack Compose、Media3、OkHttp 和 AndroidX SQLite，未包含原账号管理器或着色器。

## 构建

使用 JDK 21、Android SDK Platform 35、Build Tools 35.0.0 和 Platform Tools。设置 ANDROID_HOME 或在 local.properties 填写 sdk.dir。

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.example.piliplus.nativeapp/.MainActivity
```

Android 7.0 及以上。单个 APK 限定 arm64-v8a 与 armeabi-v7a。使用独立包名以便与原版并存，不读取原版数据。Debug 签名仅用于开发。

## 使用边界

游客模式可搜索 BV 号与视频、查看详情。联网功能取决于第三方接口、地区及内容授权。仅请求公开信息，访问限制或登录要求会显示错误。关注、收藏、历史与稍后再看只在本机保存。离线页仅支持通过系统文件选择器导入并播放已有视频。直播、番剧、影视、专栏详情及消息中心使用外部链接。没有账号登录、站内下载或云同步。
