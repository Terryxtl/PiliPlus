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
    OTHER("其它设置", "搜索建议与热搜"),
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
    fun read(values: Map<String, *>): T = values[key]?.takeIf(::valid) as? T ?: default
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
    override fun valid(value: Any?) = value is Int && value in range && (key != "smallCardWidth" || value == 0 || value >= 120)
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

internal val navigationNames = listOf("首页", "动态", "我的")
internal object NavigationOrder : SettingField<String>(
    SettingsGroup.NAVIGATION, "navBarSort", "Navbar编辑", "012", "长按拖动或点击箭头排序。首页和我的至少保留一个，以便打开设置"
) {
    override fun valid(value: Any?) = value is String && value.length in 1..3 &&
        value.all { it in default } && value.toSet().size == value.length && ('0' in value || '2' in value)
    fun indices(values: Map<String, *>) = read(values).map(Char::digitToInt)
}

// Keys already used by native playback, search and backup must retain their type and meaning.
internal object AppSettings {
    val incognito = Flag(SettingsGroup.PRIVACY, "private", "无痕模式", false,
        "不新增观看和搜索记录，暂停搜索建议与播放进度同步")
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
    val comments = Flag(SettingsGroup.COMMENT, "showVideoReply", "显示视频评论", true)
    val sort = Option(SettingsGroup.COMMENT, "replySortType", "评论展示", 0, choices("最热", "最新"))
    val record = Flag(SettingsGroup.COMMENT, "saveReply", "记录评论", true, "关闭后不再添加本机评论记录，保留已有记录")
    val lines = NumberField(SettingsGroup.COMMENT, "replyLengthLimit", "评论折叠行数", 6, 0..100, "行", "0 行为不折叠")
    val mentions = NumberField(SettingsGroup.COMMENT, "blockReplyAtCount", "屏蔽评论@数量", 0, 0..100, "个", "达到此数量时隐藏，0 为禁用")
    val mentionOnly = Flag(SettingsGroup.COMMENT, "blockAtOnlyReply", "屏蔽只包含@的评论", false)
    val words = WordsField(SettingsGroup.COMMENT, "banWordForReply", "评论关键词过滤")
    val speed = ScaleField(SettingsGroup.PLAYER, "playSpeedDefault", "默认播放倍速", 1f, .25f..4f)
    val boost = ScaleField(SettingsGroup.PLAYER, "longPressSpeedDefault", "长按倍速", 3f, 1f..4f)
    val doubleSeek = Flag(SettingsGroup.PLAYER, "enableQuickDouble", "双击快退/快进", true)
    val doubleSeconds = Option(SettingsGroup.PLAYER, "fastForBackwardDuration", "双击快进/快退时长", 10,
            listOf(5, 10, 15).associateWith { "$it 秒" })
    val volumeSwipe = Flag(SettingsGroup.PLAYER, "enableSlideVolumeBrightness", "左右侧滑动调节亮度/音量", true)
    val seekSeconds = Option(SettingsGroup.PLAYER, "sliderDuration", "滑动快进/快退时长", 90,
            listOf(25, 50, 90, 100).associateWith { "$it 秒" })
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
    val fields = listOf(
        incognito, history,
        Flag(SettingsGroup.VIDEO, "separateTracks", "请求分离音视频轨道（DASH）", false, "下次打开视频时生效"),
        Option(SettingsGroup.VIDEO, "quality", "默认清晰度", 32, listOf(16, 32, 64, 80).associateWith(::qualityLabel),
            "仅使用接口允许的画质"),
        Choice(SettingsGroup.VIDEO, "preferredVideoCodec", "首选解码格式", "AVC",
            mapOf("AVC" to "AVC (H.264)", "HEVC" to "HEVC (H.265)", "AV1" to "AV1"),
            "多编码播放源可用时按此偏好选择，需播放器支持"),
        Choice(SettingsGroup.PLAYER, "episodeSkip", "番剧片头/片尾跳过类型", SkipAction.PROMPT.name,
            SkipAction.entries.associate { it.name to it.label }, "仅在番剧提供片头或片尾时间信息时可用"),
        Flag(SettingsGroup.PLAYER, "auto", "自动播放", true, "进入详情页自动播放"),
        Flag(SettingsGroup.PLAYER, "resume", "记忆播放", true),
        Flag(SettingsGroup.PLAYER, "continuePlayingPart", "续播上次分P", true, "登录后记忆播放开启时生效"),
        Flag(SettingsGroup.PLAYER, "autoNext", "自动连播", false),
        speed,
        boost,
        doubleSeek,
        doubleSeconds,
        volumeSwipe,
        seekSeconds,
        related,
        Flag(SettingsGroup.PLAYER, "enableAutoEnter", "自动全屏", false),
        Flag(SettingsGroup.PLAYER, "enableAutoExit", "自动退出全屏", true),
        Flag(SettingsGroup.PLAYER, "autoPiP", "后台画中画", false),
        Flag(SettingsGroup.PLAYER, "showFsLockBtn", "全屏显示锁定按钮", true),
        subtitles,
        subFont,
        fullSubFont,
        subSides,
        subBottom,
        subOpacity,
        Flag(SettingsGroup.DANMAKU, "dm", "显示弹幕", true, "弹幕开关"),
        tapDm,
        dmHeight,
        Flag(SettingsGroup.DANMAKU, "showVipDanmaku", "显示会员彩色弹幕", true),
        mergeDm,
        dmOpacity,
        dmFont,
        comments, lines, record, mentions, mentionOnly, words, sort,
        defaultComments,
        theme, accent, black, font, scale, width, panels, rail, labels, initial, NavigationOrder, directExit, suggest, hot,
    )
    val byKey = fields.associateBy { it.key }
    private fun choices(vararg values: String) = values.withIndex().associate { it.index to it.value }
}

/** Only the registered keys are ours. Never clear settings, which is shared with other features. */
internal class SettingsStore(private val prefs: SharedPreferences) {
    suspend fun save(field: SettingField<*>, value: Any): Boolean {
        if (!field.valid(value)) return false
        return if (field.key == "autoNext") {
            write(mapOf(field.key to value, "videoPlayOrder" to null, "videoListCycle" to null))
        } else write(mapOf(field.key to value))
    }

    suspend fun reset(group: SettingsGroup? = null): Boolean {
        val fields = AppSettings.fields.filter { group == null || it.group == group }
        val keys = fields.map { it.key }.toMutableList()
        if (group == null || group == SettingsGroup.PLAYER) keys += listOf("videoPlayOrder", "videoListCycle", "cachePlayOrder")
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
    fun snapshot() = prefs.all.filterKeys { it in AppSettings.byKey }
    var values by remember(prefs) { mutableStateOf(snapshot()) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key in AppSettings.byKey) values = snapshot()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        values = snapshot()
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return values
}
