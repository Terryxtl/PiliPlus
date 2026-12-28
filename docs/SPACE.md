# Astra 用户空间回归

对照上游 `bggRGjQaUbCoE/PiliPlus@cc14046fe1af6a1722e3929fa44e835d1a82ef5e` 的 `member`、`member_contribute`、`member_video_web`、`member_favorite`、`member_dynamics`、`member_profile` 和 `member_shop`。原生基线为 `Terryxtl/PiliPlus@fab79e7a5354033fd084c132d2102c0c34b7762c`。

## 入口与边界

- 用空间链接或作者入口进入 `Member`。关注、粉丝数可点，资料可折叠。空间搜索、收藏详情和私信先退回空间。本人可以从空间进入隐私、账号资料和发布动态。
- 投稿复用网页投稿的三种排序、页码与跳页，增加普通分区。按 tid 或 special_type 保存选择，返回后恢复对应页。网页投稿独立入口沿用上游的特殊分类和课程。
- 公开收藏分为创建、订阅两组，分别折叠、翻页和重试。类型 0、11 走资源列表，21 走合集列表。只展示可播放的视频。隐藏、失效的夹和无效视频不展示。公开请求遇到隐私限制时不尝试切换身份。本人私有资源仍从在线收藏进入。
- 关注、取消关注、分组、加入和移出黑名单使用现有账号网关和确认框。私信沿用 WhisperConversation，进入会话的已读规则由私信模块处理。空间直接调用现有动态卡片，置顶只为本人内容显示。
- 账号资料核对返回 UID。个性签名保留原有二次确认和保存流程。昵称、性别和出生年月支持本地预览，昵称和日期可手动复制。上游写接口依赖应用授权，当前客户端未持有相应凭据，需用户在官方页面填写、保存并返回刷新。头像仍走官方入口。
- 橱窗保留只读列表，游客、无商品或失败时可从系统选择器打开网页空间。商品只支持校验过的 https 地址，无自动购买行为。

## 复现

在 SDK 35、JDK 21、Gradle 8.11.1 下执行。使用离线缓存时将 `robolectric.dependency.dir` 指向包含 Android 15 测试 jar 的目录。

```sh
gradle --offline --max-workers=1 --no-parallel :app:testDebugUnitTest --tests 'com.example.piliplus.nativeapp.Space*'
```

`SpaceMemberEntryTest` 通过 MainActivity 的 ACTION_VIEW 路由进入空间，用合成账号、内存数据库、Bili 伪响应和拦截器驱动界面。浏览器跳转只检查 Robolectric 捕获的 Intent。网络、真实账号、授权、交易和真机均未验收。集成时要复核私信、动态卡片和关系分组的既有函数签名，并由集成者统一执行全量回归和双 ARM 构建。
