# 首页入口和验收范围

对照 [PiliPlus cc14046](https://github.com/bggRGjQaUbCoE/PiliPlus/tree/cc14046fe1af6a1722e3929fa44e835d1a82ef5e/lib)，账号扩展基于原生分支 `fab79e7`。以下入口可由游客操作。接口可能拒绝游客请求，此时会显示错误并允许手动重试。

## 首页 → 分区

左侧为可滚动榜单选择栏。保留服务端顺序，重复项取第一次出现的位置。点投稿进入视频，点剧集卡片进入对应季或分集，长按有图片的卡片查看或分享封面，Android 10 起可以保存到相册。投稿按上游横卡显示发布时间、播放与弹幕数、角标、时长或已看进度。服务端提供受支持的剧集链接时优先打开剧集，保留原视频编号用于本机菜单。下拉或点列表末尾“刷新”重新获取当前榜。再次点当前榜或顶部“分区”，先回顶部，已在顶部时刷新。

|来源|类别与上游参数|响应|
|---|---|---|
|投稿榜 `/x/web-interface/ranking/v2`|全站 0、动画 1005、音乐 1003、舞蹈 1004、游戏 1008、知识 1010、科技 1012、运动 1018、汽车 1013、美食 1020、动物 1024、鬼畜 1007、时尚 1014、娱乐 1002、影视 1001。使用 `rid` 和 `type=all`| `data.list` |
|番剧榜 `/pgc/web/rank/list`|番剧 1。使用 `season_type` 和 `day=3`| `result.list` |
|其余剧集榜 `/pgc/season/rank/web/list`|国创 4、记录 3、电影 2、剧集 5、综艺 7。使用 `season_type` 和 `day=3`| `data.list` |

分类顺序和请求见上游 `models/common/rank_type.dart`、`pages/rank/zone/controller.dart`、`http/video.dart`。榜单缓存于本次 Activity，切换时取消进行中的请求。重建后按已保存的类别和滚动位置重新加载。无效剧集跳转会被丢弃，有有效季号时可回退至该季。剧集播放仍受原有权限检查约束。

“我的 → 设置 → 推荐与动态过滤”中的作者屏蔽、标题、分区名、最低播放量、点赞率适用于综合热门及投稿榜。时长、已关注豁免和推荐卡的本机隐藏标记不用于排行榜。剧集榜不应用投稿规则。

## 我的 → 设置 → 首页标签页

勾选要显示的标签，长按拖动手柄排序，或使用上移、下移按钮。至少保留一项。保存和重置在下次启动生效。启动优先显示“推荐”，隐藏推荐时打开首项。旋转设备不丢弃编辑草稿。这里编辑首页上方六项，不涉及底部导航。对照上游 `pages/setting/pages/bar_set.dart` 和 `pages/home/controller.dart`。

## 我的 → 设置 → 推荐与动态过滤 → 首页推荐来源

- Web 端保留原生端默认值，使用网页 V8 参数，每页请求 20 条。固定上游在没有旧配置时默认使用 App 端。
- 桌面端使用同一网页接口及 V1 参数，每页请求 30 条。初始和刷新发送 `fresh_type=0`，翻页发送 4，按上游代码实际分支执行。
- App 端向 `app.bilibili.com/x/v2/feed/index` 默认发起游客请求。游客只携带基础分页和显示参数，不伪造设备标识或账号授权。解析可播放的投稿和支持的剧集链接，过滤广告。失败时不会切换来源。
- 切换后返回首页查看。默认“更多操作 → 不感兴趣”只在本机隐藏并可撤销。游客、各 UID 的隐藏与作者屏蔽分别保存。
- “我的 → 账号管理 → 个性化推荐”仅授权当前登录实例。Web 和桌面端使用该账号的网页会话及 WBI 参数。App 端需要未过期的 App 授权。切换账号或重新启动后需重新开启。
- 当 App 卡片携带有效的 goto、param 和原因 ID 时，点“提交 · 原因”才向 `/x/feed/dislike` 发送一次请求。反馈与不感兴趣分别使用 feedback_id 或 reason_id。成功后隐藏并提供 `/x/feed/dislike/cancel` 撤销。失败保留卡片，选择“仅本机隐藏”不发请求。
- “保留首页推荐刷新”和“显示上次看到位置提示”默认开启。当前推荐页下拉刷新时，新内容排在前面，旧内容按视频编号去重，超过 200 条时仅保留前 50 条。加载失败保留原内容，可从顶部重试。点“上次看到这里”再次刷新。仅在当前页面保留，不跨来源或重新启动。

对照 `pages/rcmd/controller.dart`、`models/home/rcmd/result.dart`、`common/widgets/video_popup_menu.dart`。在 API 35 Robolectric 上通过合成请求和内存库检查应用入口，可复测以下套件。

```sh
bash gradlew :app:testDebugUnitTest --tests '*.Rank*Test' --tests '*.HomeTabsEntryTest' \
    --tests '*.RecommendationEntryTest' --tests '*.FeedFiltersTest' --tests '*.WideHomeTest'
```

还需在两种 ARM 真机上核对生产响应、真实登录、网络中断恢复、画面和触控。静态 ABI、签名和 16 KiB 检查不能替代设备安装测试。
