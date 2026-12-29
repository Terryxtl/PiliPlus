package com.example.piliplus.nativeapp

import android.content.SharedPreferences
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class SettingsGroup(val title: String, val summary: String) {
    PRIVACY("隐私设置", "无痕模式、记录、账号与黑名单"),
    VIDEO("音视频设置", "默认画质与音轨"),
    PLAYER("播放器设置", "倍速、手势、播放进度与全屏"),
    SUBTITLE("字幕设置", "字幕选择偏好、字号与边距"),
    DANMAKU("弹幕设置", "点击弹幕、行高、颜色与合并"),
    COMMENT("评论设置", "过滤、折叠、记录与排序"),
    STYLE("外观设置", "主题、字号、界面缩放与列宽"),
    NAVIGATION("导航设置", "侧边栏、启动页与导航顺序"),
    OTHER("其它设置", "搜索、链接、触感与热门入口"),
}

internal sealed class SettingField<T : Any>(
    val group: SettingsGroup,
    val key: String,
    val title: String,
    val default: T,
    val description: String,
) {
    abstract fun valid(value: Any?): Boolean
    @Suppress("UNCHECKED_CAST")
    fun read(values: Map<String, *>): T = values[key]?.takeIf(::valid) as? T ?: fallback(values)
    protected open fun fallback(values: Map<String, *>): T = default
    fun read(prefs: SharedPreferences) = read(prefs.all)
}

internal class Flag(group: SettingsGroup, key: String, title: String, default: Boolean, description: String = "") :
    SettingField<Boolean>(group, key, title, default, description) {
    override fun valid(value: Any?) = value is Boolean
}

internal open class Choice<T : Any>(group: SettingsGroup, key: String, title: String, default: T,
                                    val choices: Map<T, String>, description: String = "") :
    SettingField<T>(group, key, title, default, description) {
    override fun valid(value: Any?) = choices.keys.any { it == value }
}

internal class Option(group: SettingsGroup, key: String, title: String, default: Int, choices: Map<Int, String>,
                      description: String = "") : Choice<Int>(group, key, title, default, choices, description)

internal class NumberField(group: SettingsGroup, key: String, title: String, default: Int, val range: IntRange,
                           val unit: String, description: String = "") :
    SettingField<Int>(group, key, title, default, description) {
    override fun valid(value: Any?) = value is Int && value in range && ((key != "smallCardWidth" && key != "recommendCardWidth") || value == 0 || value >= 120)
}

internal class ScaleField(group: SettingsGroup, key: String, title: String, default: Float,
                          val range: ClosedFloatingPointRange<Float>, description: String = "") :
    SettingField<Float>(group, key, title, default, description) {
    override fun valid(value: Any?) = value is Float && value in range
}

internal class WordsField(group: SettingsGroup, key: String, title: String) :
    SettingField<String>(group, key, title, "", "每行一个关键词，忽略大小写。留空关闭过滤") {
    override fun valid(value: Any?) = value is String && value.length <= 4096 && value.lines().size <= 100
}

internal val memberTabs = listOf("主页", "投稿", "动态", "合集", "收藏", "资料", "专栏", "图文", "追番", "投币", "点赞")
internal val navigationNames = listOf("首页", "动态", "我的")
internal abstract class OrderedItems(key: String, title: String, val names: List<String>, description: String) :
    SettingField<String>(SettingsGroup.NAVIGATION, key, title, names.indices.joinToString(""), description) {
    override fun valid(value: Any?) = value is String && value.length <= names.size &&
        value.all { it in default } && value.toSet().size == value.length
    fun indices(values: Map<String, *>) = read(values).map(Char::digitToInt)
}

internal object MineOrder : OrderedItems("mineCardOrder", "我的页卡片",
    listOf("离线缓存", "观看记录", "我的收藏", "稍后再看", "追番追剧", "我的关注", "评论记录"),
    "调整我的页面中本机入口的顺序和可见性。账号与设置始终保留")

internal object NavigationOrder : OrderedItems(
    "navBarSort", "Navbar编辑", navigationNames, "长按拖动或点击箭头排序。首页和我的至少保留一个，以便打开设置"
) {
    override fun valid(value: Any?) = super.valid(value) && value is String && ('0' in value || '2' in value)
}

internal class PlaybackOrderField(private val local: Boolean) : Choice<String>(
    SettingsGroup.PLAYER, if (local) "cachePlayOrder" else "videoPlayOrder",
    if (local) "本地播放顺序" else "播放顺序", VideoOrder.PAUSE.name,
    VideoOrder.entries.filterNot { local && it == VideoOrder.RELATED }.associate { it.name to it.label },
    "下次打开播放页时生效"
) {
    override fun fallback(values: Map<String, *>) = when {
        !local && values["videoListCycle"] == true -> VideoOrder.CYCLE.name
        values["autoNext"] == true -> VideoOrder.ORDER.name
        else -> default
    }
}

// Keys already used by native playback, search and backup must retain their type and meaning.
internal object AppSettings {
    val incognito = Flag(SettingsGroup.PRIVACY, "private", "无痕模式", false,
        "不新增观看和搜索记录，隐藏搜索历史，暂停搜索建议、发现、默认词与播放进度同步")
    val history = Flag(SettingsGroup.PRIVACY, "recordSearchHistory", "记录搜索历史", true, "无痕模式下不记录")
    val theme = Option(SettingsGroup.STYLE, "theme", "主题模式", 0, choices("跟随系统", "亮色", "暗色"))
    val accent = Option(SettingsGroup.STYLE, "themeColor", "应用主题", 0, choices("翠绿", "樱粉", "海蓝", "紫罗兰", "系统动态色"),
        "系统动态色需 Android 12 或更高版本")
    val black = Flag(SettingsGroup.STYLE, "isPureBlackTheme", "纯黑主题", false, "仅在暗色模式下生效")
    val font = ScaleField(SettingsGroup.STYLE, "defaultTextScale", "App字体设置", 1f, .8f..1.5f, "在系统字号基础上调整")
    val scale = ScaleField(SettingsGroup.STYLE, "uiScale", "界面缩放", 1f, .8f..1.3f)
    val width = NumberField(SettingsGroup.STYLE, "smallCardWidth", "列表宽度（dp）限制", 0, 0..480, "dp",
        "首页与搜索的卡片最小宽度，0 为自动，手动范围 120–480")
    val rail = Option(SettingsGroup.NAVIGATION, "useSideBar", "改用侧边栏", 0, choices("自动适配", "侧边栏", "底部导航栏"))
    val labels = Flag(SettingsGroup.NAVIGATION, "hideSideBarLabel", "隐藏侧边栏文字", false)
    val panels = Flag(SettingsGroup.NAVIGATION, "horizontalScreen", "横屏适配", true, "宽屏时并排显示内容")
    val initial = Option(SettingsGroup.NAVIGATION, "defaultPage", "默认启动页", 0, navigationNames.withIndex().associate { it.index to it.value })
    val directExit = Flag(SettingsGroup.NAVIGATION, "directExitOnBack", "返回时直接退出", false, "在任意根页面返回时不再切回导航首项")
    val suggest = Flag(SettingsGroup.OTHER, "searchSuggestion", "搜索建议", true, "输入关键词时获取联想词，无痕模式下关闭")
    val hot = Flag(SettingsGroup.OTHER, "enableHotKey", "大家都在搜", true, "在搜索页显示热搜")
    val discovery = Flag(SettingsGroup.OTHER, "enableSearchRcmd", "搜索发现", true, "显示推荐搜索词，无痕模式下关闭")
    val calendar = Flag(SettingsGroup.OTHER, "showPgcTimeline", "展示追番时间表", true, "在番剧页查看番剧与国创的更新日程")
    val ai = Flag(SettingsGroup.OTHER, "enableAi", "启用AI总结", true, "在视频简介中显示 AI 摘要入口，点击后才请求内容")
    val chapters = Flag(SettingsGroup.PLAYER, "showViewPoints", "显示视频分段信息", true, "控制章节列表和进度条上的分段标记")
    val expandIntro = Flag(SettingsGroup.PLAYER, "alwaysExpandIntroPanel", "默认展开视频简介", false, "关闭时，超过三行的简介可以手动展开")
    val expandWide = Flag(SettingsGroup.PLAYER, "expandIntroPanelH", "横屏自动展开视频简介", false)
    val popular = Flag(SettingsGroup.OTHER, "showHotRcmd", "显示热门推荐", true, "在热门页显示每周必看和入站必刷")
    val http2 = Flag(SettingsGroup.OTHER, "enableHttp2", "启用HTTP/2", true, "公开读取请求允许协商 HTTP/2。关闭时使用 HTTP/1.1")
    val retry = NumberField(SettingsGroup.OTHER, "retryCount", "连接重试次数", 0, 0..5, "次",
        "仅公开读取遇到连接、解析或超时错误时重试，0 为禁用。登录、写入和媒体下载不受影响")
    val interval = NumberField(SettingsGroup.OTHER, "retryDelay", "连接重试间隔", 500, 100..3000, "毫秒",
        "实际等待为间隔乘以本次重试序号")
    val browser = Flag(SettingsGroup.OTHER, "openInBrowser", "使用外部浏览器打开链接", false,
        "非站内网页交给系统处理。支持的站内链接仍优先打开原生页面")
    val feedback = Flag(SettingsGroup.OTHER, "feedBackEnable", "震动反馈", false, "切换导航和保存偏好时，遵循系统触感设置")
    val hideLikes = Flag(SettingsGroup.PRIVACY, "disableLikeMsg", "消息页禁用“收到的赞”功能", false, "隐藏入口，不计入首页未读提醒")
    val filterRelated = Flag(SettingsGroup.OTHER, "applyFilterToRelatedVideos", "过滤器也应用于详情页相关视频", true,
        "相关列表和相关推荐连播均使用推荐过滤规则，已关注作者不豁免")
    val homeMotion = Flag(SettingsGroup.NAVIGATION, "mainTabBarView", "首页切换页面动画", false, "在首页、动态、我的之间切换时滑入")
    val springDuration = NumberField(SettingsGroup.NAVIGATION, "tabSpringMs", "滑动动画弹簧参数 · 周期", 300, 120..800, "毫秒",
        "调整点按或滑动首页分区时的切换速度")
    val springBounce = NumberField(SettingsGroup.NAVIGATION, "tabSpringBounce", "滑动动画弹簧参数 · 回弹", 0, 0..60, "%",
        "0 为临界阻尼，数值越大回弹越明显")
    val pageMotion = Option(SettingsGroup.NAVIGATION, "nativePageTransition", "页面过渡动画", 0, choices("关闭", "淡入", "左右滑入", "向上滑入"))
    val materialBar = Flag(SettingsGroup.NAVIGATION, "enableMYBar", "MD3样式底栏", true, "关闭后使用紧凑底栏")
    val floating = Flag(SettingsGroup.NAVIGATION, "floatingNavBar", "悬浮底栏", false)
    val tablet = Flag(SettingsGroup.NAVIGATION, "optTabletNav", "优化平板导航栏", true, "在宽屏侧栏并排显示图标和文字")
    val collapseTop = Flag(SettingsGroup.NAVIGATION, "hideTopBar", "首页顶栏收起", true, "上滑列表隐藏搜索栏，下滑恢复")
    val collapseBottom = Flag(SettingsGroup.NAVIGATION, "hideBottomBar", "首页底栏收起", true, "上滑列表隐藏底栏，下滑恢复")
    val collapseMode = Option(SettingsGroup.NAVIGATION, "barHideType", "顶/底栏收起类型", 1, choices("即时", "同步"))
    val darkPlayer = Flag(SettingsGroup.STYLE, "darkVideoPage", "视频播放页使用深色主题", false, "视频、番剧与本机播放页")
    val homeWidth = NumberField(SettingsGroup.STYLE, "recommendCardWidth", "首页推荐卡片宽度", 0, 0..480, "dp",
        "0 为沿用列表宽度，手动范围 120–480")
    val imageQuality = NumberField(SettingsGroup.STYLE, "defaultPicQa", "图片质量", 100, 1..100, "%", "支持的封面与图片缩略图，100 为原图")
    val previewQuality = NumberField(SettingsGroup.STYLE, "previewQuality", "查看大图质量", 100, 1..100, "%", "动态、评论和排行的大图，100 为原图")
    val dimImages = Option(SettingsGroup.STYLE, "imageShade", "深色下图片颜色叠加", 0,
        choices("原色", "减暗 15%", "减暗 30%", "减暗 45%", "暖色"), "大图不受影响")
    val member = Option(SettingsGroup.NAVIGATION, "nativeMemberTab", "用户页默认展示TAB", 0,
        memberTabs.withIndex().associate { it.index to it.value })
    val refreshDistance = NumberField(SettingsGroup.OTHER, "pullIndicatorDp", "刷新指示器高度", 80, 40..160, "dp",
        "推荐、榜单与搜索列表下拉刷新的触发距离")
    val horizontalSlop = NumberField(SettingsGroup.OTHER, "touchSlopH", "横向滑动阈值", 0, 0..64, "dp",
        "横滑切换首页分区的起始距离，0 跟随系统")
    val frameRate = Option(SettingsGroup.STYLE, "nativeFrameRate", "屏幕帧率", 0,
        mapOf(0 to "跟随系统", 1 to "当前分辨率最高帧率", 60 to "60 Hz", 90 to "90 Hz", 120 to "120 Hz", 144 to "144 Hz"),
        "仅向系统请求当前分辨率支持的帧率。不可用时跟随系统")
    val videoOrder = PlaybackOrderField(false)
    val localOrder = PlaybackOrderField(true)
    val comments = Flag(SettingsGroup.COMMENT, "showVideoReply", "显示视频评论", true)
    val sort = Option(SettingsGroup.COMMENT, "replySortType", "评论展示", 0, choices("最热", "最新"))
    val record = Flag(SettingsGroup.COMMENT, "saveReply", "记录评论", true, "关闭后不再添加本机评论记录，保留已有记录")
    val lines = NumberField(SettingsGroup.COMMENT, "replyLengthLimit", "评论折叠行数", 6, 0..100, "行", "0 行为不折叠")
    val mentions = NumberField(SettingsGroup.COMMENT, "blockReplyAtCount", "屏蔽评论@数量", 0, 0..100, "个", "达到此数量时隐藏，0 为禁用")
    val mentionOnly = Flag(SettingsGroup.COMMENT, "blockAtOnlyReply", "屏蔽只包含@的评论", false)
    val foldDepth = NumberField(SettingsGroup.COMMENT, "foldDepth", "线程式评论折叠阈值", 0, 0..18, "层",
        "0 为不折叠。楼中楼从第 0 层开始，按设定层级折叠下级回复")
    val filterIntro = Flag(SettingsGroup.COMMENT, "filterIntro", "屏蔽复制简介评论", false,
        "隐藏正文与视频简介完全相同的主评论")
    val threadSort = Option(SettingsGroup.COMMENT, "reply2SortType", "楼中楼评论展示", 0, choices("按时间", "按热度"))
    val goodsReplies = Flag(SettingsGroup.COMMENT, "antiGoodsReply", "屏蔽带货评论", false)
    val words = WordsField(SettingsGroup.COMMENT, "banWordForReply", "评论关键词过滤")
    val speed = ScaleField(SettingsGroup.PLAYER, "playSpeedDefault", "默认播放倍速", 1f, .25f..4f)
    val boost = ScaleField(SettingsGroup.PLAYER, "longPressSpeedDefault", "长按倍速", 3f, 1f..4f)
    val doubleSeek = Flag(SettingsGroup.PLAYER, "enableQuickDouble", "双击快退/快进", true)
    val doubleSeconds = Option(SettingsGroup.PLAYER, "fastForBackwardDuration", "双击快进/快退时长", 10,
            listOf(5, 10, 15).associateWith { "$it 秒" })
    val volumeSwipe = Flag(SettingsGroup.PLAYER, "enableSlideVolumeBrightness", "左右侧滑动调节亮度/音量", true)
    val slideFullscreen = Flag(SettingsGroup.PLAYER, "enableSlideFS", "中间滑动进入/退出全屏", true)
    val reverseFullscreen = Flag(SettingsGroup.PLAYER, "fullScreenGestureReverse", "全屏手势反向", false, "向下进入全屏，向上退出")
    val relativeSeek = Flag(SettingsGroup.PLAYER, "useRelativeSlide", "滑动快进/快退使用相对时长", false,
        "开启时，滑动时长数值按视频总时长的百分比计算")
    val longControls = Flag(SettingsGroup.PLAYER, "enableLongShowControl", "延长播放控件显示时间", false, "播放时显示 30 秒")
    val pipHideDm = Flag(SettingsGroup.PLAYER, "pipNoDanmaku", "画中画不加载弹幕", false)
    val orientation = Option(SettingsGroup.PLAYER, "fullScreenMode", "默认全屏方向", 0,
        choices("按视频方向（默认）", "不改变当前方向", "强制竖屏", "强制横屏", "窄长屏按视频方向，近方屏竖屏", "按重力转屏"))
    val bottomProgress = Option(SettingsGroup.PLAYER, "btmProgressBehavior", "底部进度条展示", 0,
        choices("始终展示", "始终隐藏", "仅全屏时展示", "仅全屏时隐藏"))
    val dragSub = Flag(SettingsGroup.SUBTITLE, "enableDragSubtitle", "启用拖拽字幕调整底部边距", false)
    val temporaryPlayer = Flag(SettingsGroup.PLAYER, "tempPlayerConf", "播放器设置仅对当前生效", false,
        "播放时调整音轨、编码、播放顺序与片头片尾跳过模式时不修改默认设置")
    val expandPortrait = Flag(SettingsGroup.PLAYER, "enableVerticalExpand", "竖屏扩大展示", false,
        "在小屏中将竖视频区域扩大为正方形，宽屏中使用 9:16")
    val playbackKeys = Flag(SettingsGroup.PLAYER, "keyboardControl", "启用键盘控制", true,
        "播放器聚焦时，空格播放或暂停，F 全屏，D 弹幕，M 静音，左右键跳转，方括号切换分集")
    val screenshot = Flag(SettingsGroup.PLAYER, "showFsScreenshotBtn", "全屏显示截图按钮", true,
        "仅投稿视频，保存到所选文件。受保护画面和无痕模式不可用")
    val batteryLevel = Flag(SettingsGroup.PLAYER, "showBatteryLevel", "全屏显示电池电量", true)
    val seekSeconds = Option(SettingsGroup.PLAYER, "sliderDuration", "滑动快进/快退时长", 90,
            listOf(25, 50, 90, 100).associateWith { "$it 秒（相对时长 $it%）" })
    val related = Flag(SettingsGroup.PLAYER, "showRelatedVideo", "视频页显示相关视频", true)
    val defaultComments = Flag(SettingsGroup.COMMENT, "defaultShowComment", "默认展示评论区", false)
    val subtitles = Option(SettingsGroup.SUBTITLE, "subtitlePreferenceV2", "字幕选择偏好", 0,
            choices("默认不显示字幕", "优先非 AI 字幕", "跳过 AI 字幕", "静音时优先非 AI，否则跳过 AI"))
    val subFont = ScaleField(SettingsGroup.SUBTITLE, "subtitleFontScale", "字幕字号缩放", 1f, .75f..2f)
    val fullSubFont = ScaleField(SettingsGroup.SUBTITLE, "subtitleFontScaleFS", "全屏字幕字号缩放", 1.5f, .75f..2f)
    val subSides = NumberField(SettingsGroup.SUBTITLE, "subtitlePaddingH", "字幕水平边距", 24, 0..120, "dp")
    val subBottom = NumberField(SettingsGroup.SUBTITLE, "subtitlePaddingB", "字幕底部边距", 24, 0..180, "dp")
    val subOpacity = ScaleField(SettingsGroup.SUBTITLE, "subtitleBgOpacity", "字幕背景不透明度", .67f, 0f..1f)
    val tapDm = Flag(SettingsGroup.DANMAKU, "enableTapDm", "启用点击弹幕", true)
    val dmHeight = ScaleField(SettingsGroup.DANMAKU, "danmakuLineHeight", "弹幕行高", 1.6f, 1f..4f)
    val mergeDm = Flag(SettingsGroup.DANMAKU, "mergeDanmaku", "合并弹幕", false)
    val dmOpacity = ScaleField(SettingsGroup.DANMAKU, "danmakuOpacity", "弹幕不透明度", 1f, .05f..1f)
    val dmFont = ScaleField(SettingsGroup.DANMAKU, "danmakuFontScale", "弹幕字号缩放", 1f, .5f..3f)
    val dmVip = Flag(SettingsGroup.DANMAKU, "showVipDanmaku", "显示会员彩色弹幕", true)
    val dmAdvanced = Flag(SettingsGroup.DANMAKU, "showAdvancedDanmaku", "显示高级动画弹幕", true)
    val dmArea = ScaleField(SettingsGroup.DANMAKU, "danmakuShowArea", "弹幕显示区域比例", .5f, .1f..1f)
    val dmScrollTime = ScaleField(SettingsGroup.DANMAKU, "danmakuDuration", "滚动弹幕时长（秒）", 7f, 2f..15f)
    val dmFixedTime = ScaleField(SettingsGroup.DANMAKU, "danmakuStaticDuration", "固定弹幕时长（秒）", 4f, 1f..15f)
    val dmStroke = ScaleField(SettingsGroup.DANMAKU, "danmakuStrokeWidth", "弹幕描边宽度", 1.5f, 0f..5f)
    val liveMedal = Flag(SettingsGroup.DANMAKU, "showMedal", "显示直播粉丝勋章", true)
    val liveOverlay = Flag(SettingsGroup.DANMAKU, "enableShowLiveDanmaku", "直播默认开启屏幕弹幕", true)
    val fields = listOf(
        incognito, history, *LivePrefs.fields.toTypedArray(),
        Flag(SettingsGroup.VIDEO, "separateTracks", "请求分离音视频轨道（DASH）", false, "下次打开视频时生效"),
        Option(SettingsGroup.VIDEO, "quality", "默认清晰度", 32, listOf(16, 32, 64, 80).associateWith(::qualityLabel),
            "仅使用接口允许的画质"),
        Option(SettingsGroup.VIDEO, "preferredAudioQuality", "首选音轨", 0,
            mapOf(0 to "默认", 30216 to "64K", 30232 to "132K", 30280 to "192K", 30251 to "Hi-Res无损",
                30250 to "杜比全景声", 30255 to "杜比全景声 30255"),
            "需开启分离音视频轨道。无损和杜比需视频取流账号获授权，无痕时关闭。杜比还需 E-AC-3 解码器"),
        Choice(SettingsGroup.VIDEO, "preferredVideoCodec", "首选解码格式", "AVC",
            mapOf("AVC" to "AVC (H.264)", "HEVC" to "HEVC (H.265)", "AV1" to "AV1"),
            "多编码播放源可用时按此偏好选择，需播放器支持"),
        Choice(SettingsGroup.PLAYER, "episodeSkip", "番剧片头/片尾跳过类型", SkipAction.PROMPT.name,
            SkipAction.entries.associate { it.name to it.label }, "仅在番剧提供片头或片尾时间信息时可用"),
        Flag(SettingsGroup.PLAYER, "auto", "自动播放", true, "进入详情页自动播放"),
        Flag(SettingsGroup.PLAYER, "resume", "记忆播放", true),
        Flag(SettingsGroup.PLAYER, "continuePlayingPart", "续播上次分P", true, "登录后记忆播放开启时生效"),
        Flag(SettingsGroup.PLAYER, "autoNext", "自动连播", false, "播完分 P 和合集后继续播放相关推荐"),
        videoOrder, localOrder, speed,
        boost,
        doubleSeek,
        doubleSeconds,
        volumeSwipe, slideFullscreen, reverseFullscreen, relativeSeek,
        seekSeconds, orientation, longControls, bottomProgress, batteryLevel, temporaryPlayer,
        expandPortrait, pipHideDm, playbackKeys, screenshot,
        related,
        Flag(SettingsGroup.PLAYER, "enableAutoEnter", "自动全屏", false),
        Flag(SettingsGroup.PLAYER, "enableAutoExit", "自动退出全屏", true),
        Flag(SettingsGroup.PLAYER, "backgroundPlayback", "默认后台播放", false, "保留当前播放页时继续播放，无痕时关闭"),
        Flag(SettingsGroup.PLAYER, "autoPiP", "后台画中画", false),
        Flag(SettingsGroup.PLAYER, "showFsLockBtn", "全屏显示锁定按钮", true),
        subtitles,
        subFont,
        fullSubFont,
        subSides,
        subBottom, dragSub,
        subOpacity,
        Flag(SettingsGroup.DANMAKU, "dm", "显示弹幕", true, "弹幕开关"),
        tapDm,
        dmHeight, *DmLayoutPrefs.fields.toTypedArray(),
        dmVip, dmAdvanced, dmArea, dmScrollTime, dmFixedTime, dmStroke, liveMedal, liveOverlay,
        mergeDm,
        dmOpacity,
        dmFont,
        comments, lines, record, mentions, mentionOnly, goodsReplies, filterIntro, words, sort, threadSort, foldDepth,
        defaultComments,
        theme, accent, black, font, scale, width, panels, rail, labels, initial, NavigationOrder, directExit, suggest, hot,
        calendar, ai, chapters, expandIntro, expandWide, discovery, popular, http2, retry, interval, browser, feedback, hideLikes, filterRelated, homeMotion, pageMotion, springDuration, springBounce,
        materialBar, floating, tablet, collapseTop, collapseBottom, collapseMode, darkPlayer, homeWidth,
        imageQuality, previewQuality, dimImages, member, refreshDistance, horizontalSlop, frameRate, MineOrder,
    ) + InterfacePreferences.fields
    val byKey = fields.associateBy { it.key }
    private fun choices(vararg values: String) = values.withIndex().associate { it.index to it.value }
}

/** Only the registered keys are ours. Never clear settings, which is shared with other features. */
internal class SettingsStore(private val prefs: SharedPreferences) {
    suspend fun save(field: SettingField<*>, value: Any): Boolean {
        if (!field.valid(value)) return false
        return if (field.key == "autoNext") {
            write(mapOf(field.key to value, "videoPlayOrder" to (if (value == true) VideoOrder.RELATED.name else null), "videoListCycle" to null))
        } else if (field === AppSettings.videoOrder) {
            write(mapOf(field.key to value, "videoListCycle" to null,
                "autoNext" to (value == VideoOrder.RELATED.name)))
        } else write(mapOf(field.key to value))
    }

    suspend fun saveProxy(address: String): Boolean =
        if (address.isNotEmpty() && guestProxy(address) == null) false
        else write(mapOf(GUEST_PROXY to address.ifEmpty { null }))

    suspend fun reset(group: SettingsGroup? = null): Boolean {
        val fields = AppSettings.fields.filter { group == null || it.group == group }
        val keys = fields.map { it.key }.toMutableList()
        if (group == null || group == SettingsGroup.PLAYER) keys += listOf("videoPlayOrder", "videoListCycle", "cachePlayOrder")
        if (group == null || group == SettingsGroup.OTHER) keys += GUEST_PROXY
        return write(keys.associateWith { null })
    }

    // Android publishes changes in memory even when commit() returns false. Restore affected
    // values on failure without overwriting a concurrent change from a different screen.
    private suspend fun write(changes: Map<String, Any?>): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val previous = prefs.all
            if (commit(changes)) true else {
                val current = prefs.all
                commit(changes.filter { (key, value) -> current[key] == value }.mapValues { previous[it.key] })
                false
            }
        }
    }

    private fun commit(changes: Map<String, Any?>): Boolean = try {
        val editor = prefs.edit()
        changes.forEach { (key, value) ->
            when (value) {
                null -> editor.remove(key)
                is Boolean -> editor.putBoolean(key, value)
                is Float -> editor.putFloat(key, value)
                is Int -> editor.putInt(key, value)
                is String -> editor.putString(key, value)
                is Long -> editor.putLong(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        editor.commit()
    } catch (_: RuntimeException) {
        false
    }

    private companion object { val lock = Mutex() }
}

@Composable
internal fun rememberSettings(prefs: SharedPreferences): Map<String, *> {
    fun observed(key: String) = key in AppSettings.byKey || key == "videoListCycle" || key == GUEST_PROXY
    fun snapshot() = prefs.all.filterKeys(::observed)
    var values by remember(prefs) { mutableStateOf(snapshot()) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || observed(key)) values = snapshot()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        values = snapshot()
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return values
}
