# Android 阶段验证 · 2026-12-14

[固定上游](https://github.com/bggRGjQaUbCoE/PiliPlus/tree/cc14046fe1af6a1722e3929fa44e835d1a82ef5e) · [逐屏矩阵](PARITY.md) · [原始声明](notices/upstream.md)

## 复测

使用 JDK 21、Gradle Wrapper 8.11.1、Android SDK 35 与 Build Tools 35.0.0。下列命令在仓库根目录执行。

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
apk=app/build/outputs/apk/debug/app-debug.apk
python3 tools/check_apk.py "$apk"
"$ANDROID_HOME/build-tools/35.0.0/aapt" dump badging "$apk"
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose --print-certs "$apk"
"$ANDROID_HOME/build-tools/35.0.0/zipalign" -c -P 16 4 "$apk"
sha256sum "$apk"
```

默认包名为 `com.example.piliplus.nativeapp`，minSdk 24、targetSdk 35。构建并存包需在 Gradle 命令中增加 `-PsideBySide=true`。调试密钥不入库，不同机器构建的签名和哈希可不同。

## 直播分区翻页与进房返回

基线 [828d25c](https://github.com/Terryxtl/PiliPlus/commit/828d25c8d0c52a50aa4e4fc310865acf002bc76c)。固定上游的[子分区列表](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/live_area_detail/child/view.dart)按父、子分区挂接控制器，保留列表和滚动位置，最后一张卡片触发加载。[直播卡片](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/pages/live/widgets/live_item_app.dart)调用 [PageUtils.toLiveRoom](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib/utils/page_utils.dart)，默认保留前页。仅做源码对照。原生端沿用“加载更多”，当前分区的列表和分页状态只保留在本次 Activity 内存中，网格位置由 Compose 保存。换区从第一页开始。

Robolectric API 35，411 × 850 dp，合成服务，从 MainActivity 进入首页 → 直播 → 直播分区 → 竞速。使用 `./gradlew :app:testDebugUnitTest --tests 'com.example.piliplus.nativeapp.LiveEntryTest'`。仅加测试时 8 项中 2 项失败，工具栏和系统返回后都看不到第二页房间，模拟账号和分区选择仍在。修复后 8 项全部通过。

|操作|观察结果|
|---|---|
|第二页滚到首间离屏，点房间 41，系统返回|模拟账号、分区和卡片边界相同，未重拉房间列表。再加载得到第三页，回到顶部仍有首间，页码为 1、2、3|
|游客翻页、进房切换清晰度、下播后工具栏返回|第一、二页房间均可见，同一房间去重|
|切父分区，或在竞速第二页等待期间切到全部|新父分区请求子区 0 的第一页。切到全部会取消旧请求，模拟服务延迟返回的旧房间未混入新列表|
|第二页返回 -352 再重试|保留首间，重试同一页，页码为 1、2、2，跨页重复房间只显示一次|

本地串行执行 `:app:testDebugUnitTest` 和 `:app:assembleDebug`，58 套 248 项首轮全通过，无跳过。既有话题收藏偶发超时本轮未复现，未改动该用例。默认调试包包含 arm64-v8a 与 armeabi-v7a，仓库 ELF 检查、16 KiB zipalign、aapt 和调试签名校验通过。构建工具未剥离两种原生库的调试符号，按原样打包。使用本机新调试证书，未验证覆盖安装。

未用真实账号或访问公网直播服务。未做双 ARM 真机安装、播放、原版同屏对照、旋转、进程重建或 Lint。矩阵仍为部分移植。

## 0.5.0 之后的源码接力 · 账号与消息

基线 [9bbaf50](https://github.com/Terryxtl/PiliPlus/commit/9bbaf5031297d4ef2c36b7ab65b2180640b2799e)，代码与测试 [f2e080e](https://github.com/Terryxtl/PiliPlus/commit/f2e080e29700b3b267a536109b9972aebea4c2c3)。固定上游对照范围与数据边界见[账号与消息](ACCOUNTS.md)。原版 Android 的账号模式、消息页和请求模型仅做源码对照。

### 可复测步骤

本轮没有可用的 0.5.0 预览签名。只在本机临时 Gradle 初始化脚本中关闭 debug 签名，沿用默认包名、版本代码 6 和 0.5.0 版本名。未修改项目签名或包名配置。验证产物不能安装或用于升级，不作为 APK 分发。

```sh
./gradlew :app:testDebugUnitTest --tests '*MultiAccountTest'
./gradlew :app:testDebugUnitTest --tests '*Mail*' --tests '*SignedEntryTest'
./gradlew :app:testDebugUnitTest --rerun
cat > /tmp/unsigned.gradle <<'GRADLE'
allprojects {
    plugins.withId("com.android.application") {
        androidComponents.finalizeDsl { dsl -> dsl.buildTypes.debug.signingConfig = null }
    }
}
GRADLE
./gradlew -I /tmp/unsigned.gradle :app:assembleDebug :app:lintDebug
apk=$(find app/build/outputs/apk/debug -name '*unsigned.apk' -print -quit)
python3 tools/check_apk.py "$apk"
"$ANDROID_HOME/build-tools/35.0.0/aapt" dump badging "$apk"
"$ANDROID_HOME/build-tools/35.0.0/zipalign" -c -P 16 4 "$apk"
```

最终源码的未签名 Debug 构建成功，Lint 0 错误、29 警告。aapt 确认启动类为 `com.example.piliplus.nativeapp.MainActivity`。未签名文件 SHA-256 `eca96464339b4a6ed8b4348ecc01cac4ff022aa9135de31c99cb8897f332d811`，apksigner 按预期没有找到签名。CRC 检查通过。仅含 arm64-v8a 和 armeabi-v7a，两个架构各有 libandroidx.graphics.path.so 的三个 PT_LOAD 段与 libsqliteJni.so 的两个 PT_LOAD 段，全部 p_align 为 `0x4000`，文件偏移与虚拟地址同余。另用 zipalign 独立验证 ZIP 16 KB 对齐通过。构建工具保留两种库的原始符号。

首次配置 Robolectric 时修正了本机 Maven 地址。首次调整“我的”菜单时，原在线历史入口在测试小屏上无法点击，把账号管理和消息移到顶栏后原测试通过。首轮强制全量执行 67 项，新增 12 项均通过。既有 EntryTest.tabsAndSearchById 的简介可见性断言失败一次，PlayerEntryTest 有四项等待 READY 超时、另一项切换画质超时。未改动播放器、搜索和相关用例的超时或可见性断言。复测使用临时 Gradle 脚本，单个测试进程堆上限 1024 MiB，串行执行，每四个类更换测试进程。

分进程复测 66 项通过，搜索和播放器全部通过。MailEntryTest 在切换系统通知时出现一次 Compose 布局重入异常。[820a846](https://github.com/Terryxtl/PiliPlus/commit/820a846ab972b7472d63781901f705773fd6ea6b) 取消首次加载时强制同步重排，刷新且列表已滚动时才请求在下一次布局回到顶部。恢复默认测试进程配置后定向 15 项通过。复测命令如下。

```sh
./gradlew :app:testDebugUnitTest --tests '*MailEntryTest' --tests '*SignedEntryTest' --tests '*EntryTest.tabsAndSearchById' --tests '*PlayerEntryTest'
./gradlew :app:testDebugUnitTest --rerun
```

820a846 恢复默认单进程强制全量时复现前述六项失败，账号和消息相关测试全部通过。再次使用分进程配置完整回归，15 个测试类共 67 项全部通过，0 失败、0 错误、0 跳过。其中本轮新增 MultiAccountTest 5 项、MailApiTest 3 项、MailEntryTest 4 项。为保持默认命令可复现，[fc4017f](https://github.com/Terryxtl/PiliPlus/commit/fc4017fb08a005a85e5eab5ed6c522fe77f81d10) 将上述测试进程配置写入 app/build.gradle。使用该配置的下一次默认命令回归中，只有简介可见性断言再次失败。模拟播放被拒后，“重试”区替换较矮的进度条，可能使提前滚入视口的简介再次移出。[d11ac35](https://github.com/Terryxtl/PiliPlus/commit/d11ac35472a957a5d8996470d8711f7bfba8b651) 让测试等简介与“重试”都出现再滚动。未延长原有 6 秒等待，保留原可见性断言，未改搜索或播放器功能。

最终在 `d11ac35472a957a5d8996470d8711f7bfba8b651` 上直接执行 `./gradlew :app:testDebugUnitTest --rerun`，无需测试初始化脚本。JUnit XML 合计 15 个测试类、67 项通过、0 失败、0 错误、0 跳过。以上记录保留中途的失败，单次通过不能保证消除测试环境的时序差异。

### 合成测试路径

使用 Robolectric API 35 的 MainActivity 和拦截器直接构造响应，账号请求不走公网。所有登录信息、UID、加密测试密钥、未读数和消息内容均为合成数据。没有真实扫码、写入、消息发送或风控处理。

|操作|验证点|
|---|---|
|我的 → 账号管理 → 扫码添加账号 → 切换 → 移除|二维码请求不携带已有登录，核对 UID 后切换。取消和确认移除非活动账号，返回后当前账号不变。原有退出后扫码、收藏与历史确认入口继续回归。|
|本机登录恢复、切换与进度|用旧版密文迁移，独立密钥、同 UID 去重、单个密钥丢失、退出后重启保持游客。取消切换、网络失败、UID 不符、旧退出确认、排队心跳和旧 -101 响应均有断言。|
|首页角标 → 回复 → 详情 → 返回 → 加载更多|重复项与循环游标不重复展示。翻页故障保留首屏，重试使用相同游标。返回检查“本次已查看”，切到提及空状态。详情时登录过期，旧正文消失，游客仅能前往个人中心。|
|我的 → 消息中心 → 收到的赞、系统通知、私信|最新与累计重复数据、点赞者、系统正文、只读单聊、错误收发人、已撤回占位、会话时间戳与历史序号。检查 HTTPS 主机、GET 方法、Cookie、无回执、重定向拒绝、异常数据和 -352。|

### 交付限制

0.5.0 的包名为 `com.example.piliplus.nativeapp.livepreview`，证书 SHA-256 见下节。本次授权环境没有对应的签名配置，未传输私钥或另造预览包名。建议由维护者在受保护的持久 QA 签名环境中保管固定密钥，构建前绑定目标 applicationId、校验证书指纹、递增 versionCode，再检查签名和两种对齐。若原签名无法恢复，新 QA 密钥无法直接覆盖旧包，应先由维护者决定迁移和数据保留方案。

未用真实账号验证网页协议、权限、未读数或实际退出效果。未在 ARM 设备验证系统 Keystore、升级迁移、扫码、后台恢复、截图保护、系统断网和原版同屏差异。未实现短信等其他登录通道、跨账号分用途授权、实时消息、媒体消息展示、发送和远端已读写入。

## 0.5.0 直播与剧集

从 `db69ce6d818c957fea0794a92f9e827fcecafccf` 串行接力。应用源码止于 [8774a69](https://github.com/Terryxtl/PiliPlus/commit/8774a690cc6672dc11d6b94741ed5167209956b2)，[57860da](https://github.com/Terryxtl/PiliPlus/commit/57860dae29bf429c5249fb9580917b90b2013358) 仅增强 ELF 检查。对照固定上游的 `lib/pages/live`、`live_area`、`live_area_detail/child`、`live_room`、`pgc`、`video/introduction/pgc`、`fav/pgc` 与 `lib/http/{live,search,video}.dart`。按原生游客路径实现，本轮只对直播和剧集使用游客请求，未修改账号或私信。

```sh
./gradlew -PsideBySide=true :app:testDebugUnitTest --tests '*LiveEntryTest' --tests '*SeasonEntryTest'
./gradlew -PsideBySide=true :app:assembleDebug :app:lintDebug
./gradlew -PsideBySide=true :app:testDebugUnitTest --rerun
ffmpeg -v error -xerror -i app/src/test/resources/player/live.ts -f null -
# 可选的游客元数据检查。独立执行，既不获取媒体也不作为单测通过依据。
./gradlew -PsideBySide=true -I tools/guest-probe.gradle :app:testDebugUnitTest --tests '*ContentProbe'
```

### 安装与验证

版本代码 6，独立包 `com.example.piliplus.nativeapp.livepreview`，显示名“PiliPlus 直播预览”，启动类 `com.example.piliplus.nativeapp.MainActivity`。本工作区未找到 0.4.0 的原签名密钥。本轮调试证书 SHA-256 为 `62edc4a2f6791cbc20a8dc883da899bf06c3d6b6d43c1660dda7d8962b0e9889`，与 0.4.0 记录的 `afc66d3f…1989e` 不同。不能覆盖 0.4.0 或共享旧记录，无须卸载旧包。只分发 APK 与源码，未导出私钥。

APK 共 18,457,597 字节，SHA-256 为 `1bb85372e11c4a844c1eaa3d29e7d8d0c80c7d89dfc59f024ffc8d9353358b3f`。使用本页顶部命令复核。APK v2 签名及 CRC 检查通过。两个对齐检查各自独立。

- `zipalign -c -P 16 4` 检查 ZIP 内条目偏移。
- `tools/check_apk.py` 检查 APK 内全部 .so 的 ELF 类别、架构和每个 PT_LOAD 的 p_align 与 p_offset、p_vaddr 同余关系。两个架构各含 libandroidx.graphics.path.so 和 libsqliteJni.so，合计 10 个 PT_LOAD，均为 0x4000。两种架构的 SQLite 库另在内存中将一个段的 p_align 改为 4096，脚本均拒绝。

预览包构建成功，Lint 0 错误、29 警告，包括未验证的外部 App Links、依赖版本、画中画和存储建议。构建工具保留了上游两个 .so 的原始符号。新增 9 项先单独通过，再单独强制运行完整套件，12 个测试类共 55 项通过，0 失败、0 错误、0 跳过。测试清单与媒体均只在测试源集，不随 APK 分发。

基线本机复跑曾有一次 EntryTest 的视频简介不可见，原 46 项的断言和超时均未改动。开发阶段暴露了模拟 403 导致的额外请求、重试时过早检查旧播放器、窄视口的分页项不可见和切季后空态等待超时。显式禁止媒体自动重试与换源，新用例采用 411 × 850 dp 视口，等待替换播放器并检查释放，切季另断言请求和新标题。原有视频简介和新增用例最终均通过，较小视口的布局仍需设备复核。

### 从应用入口验证的范围

Robolectric API 35 从 MainActivity 启动，拦截游客元数据和媒体请求。直播使用 Media3 HLS 解析合成清单及 MPEG-TS，剧集使用本地合成 MP4。播放器使用测试渲染器。样本由 `tools/make-player-fixtures.sh` 生成，直播 TS 通过 FFmpeg 完整解码。

|操作|模拟结果和边界|
|---|---|
|首页 → 直播 → 直播分区 → 竞速|选择子分区、核对父子 ID、请求下一页并按房间号去重，进房再返回保留分区。推荐接口 -352、空列表均有提示和手动重试。加载详情中返回会中断测试请求，没有后续播放请求。|
|房间详情 → 播放、暂停 → 切线路和高清|合成 HLS 达到 READY，检查媒体请求路径、选中项和暂停状态。画质以实际响应为准，切画质恢复该响应的第一条线路。只接受 HTTPS 的指定 bilivideo 子域和 AVC，未实测 FLV 或 fMP4。|
|直播间 → 弹幕、下播|读取近期文字快照，前台每 15 秒刷新，可关开。手动刷新或前台每 45 秒复查发现下播时释放播放器，移除弹幕和播放选项。另从搜索结果进房，用模拟时钟触发复查。未接实时 WebSocket、发送、礼物、醒目留言或屏蔽。|
|搜索 → 直播间链接 → CDN 拒绝|HTTP 403 只请求一次，不自动换线。测试服务恢复后点重试，确认旧播放器释放、新播放器就绪。|
|首页 → 番剧、影视，搜索 → 影视、ep 链接|切季、空分集、返回、倒序、花絮选集、模拟单段播放、切集释放，拒绝状态与分集不匹配检查。受限分集不发播放请求。未提供在线追剧、时间表、自动连播、跳片头尾或受保护内容播放。|
|剧集详情 → 本机追番追剧 → 我的 → 追番追剧|本机 SQLite 列表添加、重开与取消，和原有收藏分开。无账号写入。|

### 公网与设备边界

正常游客请求中，直播推荐 getUserRecommend 返回 HTTP 200、业务码 -352，未绕过。另用 ContentProbe 经过应用 Bili 的公开接口读取到 12 个直播父分区、番剧与影视索引各 20 条，ss835 正片目录 11 集。该季权限字段含试看标记，未获取其媒体。未验证公网子分区房间列表、房间详情、线路、弹幕、实际直播或剧集播放。

未使用真实账号。没有连接 adb 设备或 KVM。未实测安装、升级或共存、设备解码、断网恢复、长时间直播、后台系统行为、双 ARM 实机布局、旋转及与原版同屏对照。服务拒绝只显示当前限制，不通过其他接口尝试获取同一受限内容。

## 0.4.0 离线缓存

基线 `5c8bc3b7eb7780cab57a9eef41a6f15c3f47b682`，代码与测试 [6eaf2c8](https://github.com/Terryxtl/PiliPlus/commit/6eaf2c899f574a817eb3747e3d5d2e41b03359ea)。对照固定上游 `lib/pages/video/download_panel`、`lib/pages/download` 和 `lib/services/download`。保留 0.3.1 系统导入与本地播放器。

```sh
./gradlew -PsideBySide=true :app:testDebugUnitTest --tests '*Offline*'
./gradlew -PsideBySide=true :app:assembleDebug :app:lintDebug
./gradlew -PsideBySide=true :app:testDebugUnitTest --rerun
ffmpeg -v error -xerror -i app/src/test/resources/player/16.mp4 -f null -
```

用本页上方的 APK 检查命令验证并存包。版本代码 5，包名 `com.example.piliplus.nativeapp.offlinepreview`，启动类 `com.example.piliplus.nativeapp.MainActivity`。证书 SHA-256 `afc66d3f9ab5a0879198f52a78a2e95cc4e66b8ecfca7b5d09f427a1a661989e` 与旧版不同。请独立安装，不能覆盖旧版，数据目录不共用。调试签名私钥未随包或源码分发。

APK 共 18,774,821 字节，SHA-256 为 `f679030123a861e8010c8ce7104370f5132d88ca4393b06dcc1b750b5def6851`。APK v2 签名、16 KB ZIP 对齐、CRC 与 ELF 检查通过。仅 arm64-v8a 和 armeabi-v7a，两者各含 libandroidx.graphics.path.so 与 libsqliteJni.so。FFmpeg 完整解码测试样本通过。

独立预览构建和 Lint 通过，0 错误、26 警告。新增提示涉及提取器 RESULT_CONTINUE 在循环内隐式继续，以及按实际可用空间而非可回收空间估算。测试和 Lint 并行运行时，既有画中画用例等待 READY 曾超过 8 秒。早期一轮按 BV 搜索后检查简介可见性也曾失败。未改这两个用例的断言或超时。单独强制重跑 46 项全部通过，0 错误、0 失败、0 跳过，其中 OfflineEntryTest 3 项、OfflineTest 6 项。随后同一源码合并运行三个 Gradle 任务成功。

### 验收路径与边界

所有新增测试使用 Robolectric API 35、内存拦截的游客接口与 CDN 响应、仓库合成样本，未登录或向公网请求媒体。真实运行队列、文件读写、断点请求构造、Media3 容器提取与本地播放源。播放器使用测试渲染器。

|操作|本轮验证|
|---|---|
|首页 → 测试投稿 → 简介 → 缓存|无明确授权显示原因，不创建下载。获准时选 360P、加入当前分 P，检查等待 Wi-Fi、暂停、继续、取消与确认删除。|
|空间和错误重试|模拟剩余 1 字节，在媒体请求前失败。恢复空间后模拟 HTTP 403，再手动重试完成。默认预留 32 MiB。|
|我的 → 离线缓存 → 搜索 → 播放|断开模拟网络，按分集检索后打开 file URI，到达 READY、播放、暂停、跳到 2100 毫秒。关闭自动播放后重开验证精确续播，无新下载请求或在线历史。先保留再确认删除，核对缓存目录消失。|
|排队与重启|重复入队去重。写入 1024 字节后阻塞读取，暂停或中断队列实例，在同一目录重新初始化。检查暂停保留、活动任务恢复、顺序、取消后启动下一项、进度和文件缺失反馈。|
|网络与续传|模拟 Wi-Fi 丢失时停止，允许其他网络后继续并保留设置。重新请求权限，校验 Range、If-Range、强 ETag、206 的区间与长度。校验失败不拼接，200 全量响应从头覆盖。短读、损坏、授权撤回和 -352 均不能进入已完成。|

仅支持普通游客投稿。详情必须返回数值 `rights.download = 1`，分集、受限标志及画质均需符合，单段地址限定 HTTPS 的 bilivideo.com 子域且须有大小。任务不保存媒体链接和 Cookie，无自动换源或权限回退。仅在进程存活期间执行，下一次启动重新读盘。未做 DASH 分轨、多段合并、独立音质、字幕弹幕下载、合集批量管理、缓存路径设置、后台服务和系统通知。

本次 `adb devices` 无设备且无 KVM。未验证实际公网授权字段与 CDN 可用性、设备真实 Wi-Fi 切换、磁盘耗尽、系统杀进程或重启、真机离线解码、安装共存和双 ARM 同屏对照。下一步需在两种 ARM 设备用明确获准样本走上述路径，下载中强制停止后重新启动，进入飞行模式再验证回放和删除。

## 0.3.1 播放器

- [应用源码 1e525b1](https://github.com/Terryxtl/PiliPlus/commit/1e525b1878b760ff20e16a69c8af571aae05ee60) 版本代码 4。并存包 `com.example.piliplus.nativeapp.preview`，启动类 `com.example.piliplus.nativeapp.MainActivity`，显示名“PiliPlus 测试”。共 18,211,721 字节，SHA-256 为 `f864fbfc461e3c7b56de5d7da35bc7a250bf40c044651cbba396cc4770e14925`。
- 默认包和并存包分别构建、测试与 Lint 成功，各 37 项通过，失败和跳过均为 0。Lint 0 错误、23 警告，其中一项建议启用自动画中画。本次仅支持用户手动进入。APK 通过 v2 签名、16 KB ZIP 对齐、ZIP CRC 与双 ARM ELF 检查。只含 arm64-v8a、armeabi-v7a。
- 本机新证书 SHA-256 为 `cb9090da4284bd9bda403cc06ef6a1956f6a2ce071a8daa472dfc622fc1d9f2a`，与旧证书不同。不要尝试覆盖安装旧 0.2.0 或旧 0.3.0。并存包使用独立数据目录，不会继承旧版记录。
- 新增 5 项测试覆盖首页到视频的横滑跳转、左右双击边界、亮度与音量、双击播放暂停、长按变速恢复、画中画进出和比例、完全进入后台及返回。扩展原控制器用例检查播放、暂停、跳转及拒绝远程改速、循环和替换媒体。画中画测试使用 Robolectric 模拟系统支持和回调。详见[播放器记录](PLAYBACK.md)。
- 本轮 `adb devices` 无设备，也没有 KVM。未实测安装、升级、共存、系统浮窗、硬件解码、蓝牙耳机、锁屏、跨设备或实际公网播放。未使用真实账号。直播与站内缓存留待独立接力。

## 0.3.0 恢复验证

[恢复提交 1167316](https://github.com/Terryxtl/PiliPlus/commit/1167316613ef51f4b1bcd0a186cf703aebcfd00d) 的父提交为 `a6acb54f4a7c2abc9bf161fba7eff04ee3906a92`，树为 `103ea633746483ff40d0909d4787a446ea030cc9`。恢复补丁 SHA-256 为 `330cd586f83ae20a7a90e82d788597f97e06192426646a3da08d2b884451943f`。仓库 GPLv3 文件与固定上游逐字节一致，保留中英文署名、组件声明。四份合成音视频均经 FFmpeg 完整解码。

构建成功，32 项测试通过，0 失败、0 跳过。Lint 0 错误、22 警告。旧包和本机重建包各 18,211,657 字节，490 个 ZIP 条目逐一解压后内容相同。两包都通过 v2 签名、16 KB ZIP 对齐及双 ARM 检查。旧包 SHA-256 为 `1bca65c2d384943a78ffd0c120fa51c661ed41b41bdb6ad2ac6465d740059e7d`，旧证书 SHA-256 为 `9afbad5f6da6d3488b4ca31a4fe17b535b925c90b3c2d614c3018a83eb77f169`。重建包证书为上述本机新证书，未替换旧包。

## 0.2.0 结果

应用源码 [2d28a53d6](https://github.com/Terryxtl/PiliPlus/commit/2d28a53d660dae595df49fbb1eddb5e3a1d09420)。交付 APK 共 17,752,617 字节，SHA-256 为 `e03a2d0e70a99079bd06bc4b328ee4a234134c9dbbd87227ec1555f5a0d09f9c`。v2 签名校验和 `zipalign -c -P 16 4` 通过。版本代码由 1 递增为 2，包名与调试签名证书同 0.1.0，未在设备上实际验证升级安装。

Gradle 构建、Robolectric 测试和 Lint 成功。23 项测试全部通过，0 失败，0 跳过。另执行 `./gradlew :app:testDebugUnitTest --rerun` 强制复测，结果一致。Lint 0 错误、17 警告，含依赖版本提示、外部 App Links、备份规则、屏幕尺寸读取与 Kotlin 扩展建议。

- DataTest • `timedDanmakuSortedAndUnsupportedModesExcluded`, `streamMatchesAuthorizedQualityAndAudio`, `accessRestrictionIsNotAnEmptyFeed`, `drmFailsClosed`, `localLibraryKeepsShelvesSeparate`
- EntryTest • `weeklyFailureAndSwipeBackToFeed`, `tabsAndSearchById`, `settingsAndOfflineEntry`, `launcherSearchVideoAndLibrary`
- OnlineApiTest • `followingAndTimelinePagination`, `privateFolderAndOnlineSearch`, `mutationsAndPostFailureSurface`, `historyCursorResumeAndCompletion`
- SessionTest • `noCookiesNoLoginAndQrHostPinned`, `qrRoundTripPollAndRestore`, `cancelledAndMismatchedSessionNeverSaved`, `expiredSessionAndStaleActionsRejected`, `challengeDoesNotFollowRedirectOrEraseSession`, `encryptionRoundTripRandomIvTamperAndDelete`
- SignedEntryTest • `logoutThenQrLoginThroughLauncher`, `onlineHistoryDeleteRequiresConfirmation`, `foldersToDetailAndSaveMembershipDiff`
- SmokeTest • `videoLink`

本批登录、在线资料与账号写入均使用模拟数据。账号请求没有连接真实服务，播放进度上报只检查请求结构。[账号实现及未测范围](ACCOUNTS.md)列出哪些路径需要真机和受控测试环境继续核实。此前游客探测仅代表 0.1.0 的一次快照。

## 0.1.0 历史结果

应用源码版本 [9c9150863](https://github.com/Terryxtl/PiliPlus/commit/9c9150863ccbb99549a431db99ae20c7ac67792a)。交付 APK 大小 17,058,069 字节，SHA-256 为 `8676e9ef1a8fd186cd6ccdd22a55447c9e23a751cfad8932d6433a3089f1db13`。apksigner v2 和 `zipalign -c -P 16 4` 校验通过。安装入口是 `com.example.piliplus.nativeapp.MainActivity`。

构建与测试成功，10 项通过，失败、跳过均为 0。Lint 0 错误、17 警告，含 AGP 与依赖升级提示、外部域名 App Links 验证、备份规则、屏幕高度读取及 Kotlin 扩展建议。

- DataTest • `timedDanmakuSortedAndUnsupportedModesExcluded`, `streamMatchesAuthorizedQualityAndAudio`, `accessRestrictionIsNotAnEmptyFeed`, `drmFailsClosed`, `localLibraryKeepsShelvesSeparate`
- EntryTest • `weeklyFailureAndSwipeBackToFeed`, `tabsAndSearchById`, `settingsAndOfflineEntry`, `launcherSearchVideoAndLibrary`
- SmokeTest • `videoLink`

## 0.1.0 与 0.2.0 验证边界

- 入口测试在 Robolectric API 35 的 MainActivity 上运行，使用模拟的游客 HTTP 响应和 AndroidSQLiteDriver 内存库。覆盖应用首页、热搜到视频搜索、详情、评论、添加和移除收藏、返回、切换动态、输入 BV、接口拒绝后显示重试、暗色设置、离线入口和横滑回推荐。播放器在这些用例中收到拒绝响应，没有解码媒体。
- 数据测试覆盖网页链接与分 P、记录与收藏分离、搜索历史上限、弹幕时间排序及过滤、流清晰度和音视频配对、受保护流拒绝、接口错误传播。
- APK 检查验证 ZIP 完整性、ABI 集合、ELF 文件头与 Flutter 资源缺失。每个架构均含 AndroidX 图形路径和 SQLite 库。arm64-v8a 为 ELF64 / EM_AARCH64 (183)，armeabi-v7a 为 ELF32 / EM_ARM (40)。
- 云端 `adb devices` 无设备，未开放 KVM。没有在 ARM 真机安装或检查 JNI 加载、硬件解码、音画同步、触控、旋转、系统文件授权、进后台或与原版的视觉差异。模拟测试不能替代这些步骤。

## 0.1.0 游客请求

可用下列命令单独观察公开接口。该探测不使用账号，输出数量、响应的清晰度代码或错误。每个请求独立记录结果，任务成功仅表示探测运行完成。请检查标准输出。网络、版本、地区和权限可影响结果。

```sh
./gradlew -I tools/guest-probe.gradle :app:testDebugUnitTest --tests '*GuestProbe'
```

本次经云环境代理在 Robolectric 中调用应用 Bili.kt 的游客请求。下表为抽样，未保存媒体链接或账号信息。

|入口|当次结果|
|---|---|
|推荐、热门|各 20 条|
|热搜、关键词 Android 的视频检索|20 个热词、17 条视频|
|BV17x411w7KC|详情 10 个分 P，首 P CID 279786，播放信息返回清晰度代码 16，普通弹幕 1,200 条，一级评论 3 条|
|番剧、影视|修正索引参数后各 20 条|
|每周必看、入站必刷|402 个期号、98 条视频|
|直播、分区榜单|接口返回 -352，未通过，保留失败提示|

播放信息仅验证可解析出地址和清晰度。没有测量 CDN 可达性、首帧或连续播放。未测账号登录、用户关系、在线发帖等写操作。

## 下一批切入位置

1. 先在两台目标设备安装，用同一个公开视频核对原版与当前版的首页、搜索、分 P、横竖屏、记录与返回。拍摄对照图，记录每一步触控与网络结果。重点检查 Player.kt 中的音视频合流、分段进度、速度与横屏控制。Danmaku.kt 还需从 XML 普通弹幕补齐分段、高级弹幕、合并、屏蔽和互动。
2. 在 Session.kt、Login.kt 和 AccountApi.kt 上补系统密钥失效、服务端会话轮换、跨设备确认、真实授权接口契约与网络中断测试。优先补齐在线稍后再看的初始状态和同步失败重查、分组与分用途账号。Online.kt 的账号数据和游客库分开，禁止自动上传既有本机记录。
3. 在 OfflineQueue.kt 和 OfflineSource.kt 上核对明确获准的公网单文件、真机断点和进程恢复。继续对照原版分集管理、独立详情页及可用下载格式。
4. 按逐屏表核实游客直播间与剧集播放、补齐实时弹幕、在线追剧及时间表。继续对照动态互动与发布、消息推送和只读接口差异、专栏、播放器附加工具、投屏、主题及完整设置。网页跳转不算原生验收通过。
