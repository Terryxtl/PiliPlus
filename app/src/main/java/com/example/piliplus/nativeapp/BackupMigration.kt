package com.example.piliplus.nativeapp

import android.util.JsonWriter
import java.io.StringWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// Upstream cc14046, lib/utils/{storage,storage_key,storage_pref,config_archive}.dart.
// The only settings exported are ones we can also validate and convert on import.
private data class Mapping(
    val key: String,
    val native: String = key,
    val type: String = "b",
    val file: String = "settings",
    val box: String = "setting"
)

private val mappings = listOf(
    Mapping("themeMode", "theme", "i"),
    Mapping("defaultVideoQa", "quality", "i"),
    Mapping("autoPlayEnable", "auto"),
    Mapping("enableShowDanmaku", "dm"),
    Mapping("continuePlayingPart"),
    Mapping("audioPlayMode", type = "i"),
    Mapping("playRepeat", "autoNext", box = "video"),
    Mapping("enableSponsorBlock", "enabled", file = "sponsor_block"),
    Mapping("enableSaveLastData"),
    Mapping("savedRcmdTip"),
    Mapping("rcmdSource", type = "i"),
    Mapping("appRcmd"),
    Mapping("minDurationForRcmd", "rcmdMinDuration", "i"),
    Mapping("minPlayForRcmd", "rcmdMinPlay", "i"),
    Mapping("minLikeRatioForRecommend", "rcmdMinLikeRatio", "i"),
    Mapping("exemptFilterForFollowed", "rcmdExemptFollowed"),
    Mapping("banWordForRecommend", "rcmdBanWords", "s"),
    Mapping("banWordForZone", type = "s"),
    Mapping("banWordForDyn", "dynBanWords", "s"),
    Mapping("antiGoodsDyn", "dynAntiGoods"),
    Mapping("enableSearchWord", "searchDefaultWord"),
    Mapping("msgBadgeMode", type = "i"),
    Mapping("saveReply"),
    Mapping("recordSearchHistory"),
    Mapping("isPureBlackTheme"),
    Mapping("textScale", "defaultTextScale", "f"),
    Mapping("uiScale", type = "f"),
    Mapping("hideSideBarLabel"),
    Mapping("horizontalScreen"),
    Mapping("directExitOnBack"),
    Mapping("searchSuggestion"),
    Mapping("enableHotKey"),
    Mapping("showVideoReply"),
    Mapping("replyLengthLimit", type = "i"),
    Mapping("blockReplyAtCount", type = "i"),
    Mapping("blockAtOnlyReply"),
    Mapping("banWordForReply", type = "s"),
    Mapping("playSpeedDefault", type = "f", box = "video"),
    Mapping("longPressSpeedDefault", type = "f", box = "video"),
    Mapping("enableQuickDouble"),
    Mapping("enableSlideVolumeBrightness"),
    Mapping("showRelatedVideo"),
    Mapping("defaultShowComment"),
    Mapping("subtitleFontScale", type = "f"),
    Mapping("subtitleFontScaleFS", type = "f"),
    Mapping("subtitleBgOpaticy", "subtitleBgOpacity", "f"),
    Mapping("enableTapDm"),
    Mapping("danmakuLineHeight", type = "f"),
    Mapping("mergeDanmaku"),
    Mapping("danmakuOpacity", type = "f"),
    Mapping("danmakuFontScale", type = "f")
)

private val repeatOrders = listOf(VideoOrder.PAUSE, VideoOrder.ORDER, VideoOrder.SINGLE, VideoOrder.CYCLE, VideoOrder.RELATED)

internal fun migratedKeys(file: String) = mappings.filter { it.file == file }.map { it.native }.toSet() +
    if (file == "settings") setOf("videoPlayOrder", "videoListCycle") else emptySet()

internal fun nativePreferenceType(file: String, key: String): String? {
    if (file == "settings") AppSettings.byKey[key]?.let { field ->
        return when (field.default) {
            is Boolean -> "b"
            is Int -> "i"
            is Float -> "f"
            is String -> "s"
            else -> null
        }
    }
    return when (file) {
        "settings" -> when (key) {
            "coinWithLike", "videoListCycle" -> "b"
            "videoPlayOrder", "cachePlayOrder" -> "s"
            "msgUnreadTypes" -> "ss"
            "tabBarSort" -> "s"
            else -> mappings.firstOrNull { it.file == file && it.native == key }?.type
        }
        "danmaku_block" -> when (key) {
            "enabled", "hideColor", "hidePinned", "merge" -> "b"
            "minimum" -> "i"
            "rules" -> "s"
            else -> null
        }
        "sponsor_block" -> when {
            key == "enabled" -> "b"
            key.startsWith("action.") -> "s"
            else -> null
        }
        else -> null
    }
}

internal fun validateNumber(key: String, value: Int) {
    requireBackup(when (key) {
        "theme", "rcmdSource", "msgBadgeMode" -> value in 0..2
        "audioPlayMode" -> value in 0..3
        "minimum" -> value in 0..10
        "quality" -> value in listOf(16, 32, 64, 80)
        else -> value >= 0
    })
}

internal fun migrateUpstream(root: JSONObject?, search: JSONArray? = null, warnings: List<String> = emptyList()) =
    migrateUpstream(root, search, warnings, ArchiveExtras())

internal fun migrateUpstream(root: JSONObject?, search: JSONArray?, warnings: List<String>, extras: ArchiveExtras): Migration {
    val notes = warnings.toMutableList()
    val prefs = linkedMapOf<String, MutableMap<String, Any>>()
    if (root != null) {
        requireBackup(root.optJSONObject("setting") != null && root.optJSONObject("video") != null,
            "设置文件必须包含 setting 和 video")
        var skipped = root.getJSONObject("setting").length() + root.getJSONObject("video").length()
        for (field in mappings) {
            val raw = root.getJSONObject(field.box).opt(field.key) ?: continue
            val value = when (field.key) {
                "themeMode" -> when (raw) {
                    0 -> 1
                    1 -> 2
                    2 -> 0
                    else -> throw BackupError("主题值无效")
                }
                "defaultVideoQa" -> {
                    requireBackup(raw is Int && raw > 0)
                    val quality = listOf(16, 32, 64, 80).lastOrNull { it <= (raw as Int) } ?: 16
                    if (quality != raw) notes += "默认画质已调整到本机支持的 $quality 档"
                    quality
                }
                "playRepeat" -> {
                    val order = (raw as? Int)?.let(repeatOrders::getOrNull) ?: throw BackupError("连播模式无效")
                    prefs.getOrPut("settings") { linkedMapOf() }["videoPlayOrder"] = order.name
                    order == VideoOrder.ORDER || order == VideoOrder.RELATED
                }
                "audioPlayMode" -> if (raw == 4) continue else raw
                else -> if (field.type == "f" && raw is Number) raw.toFloat() else raw
            }
            requireBackup(when (field.type) {
                "f" -> value is Float && value.isFinite()
                "i" -> value is Int
                "s" -> value is String
                else -> value is Boolean
            }, "设置值类型错误")
            if (field.file == "settings") requireBackup(AppSettings.byKey[field.native]?.valid(value) != false,
                "设置 ${field.key} 超出本机支持范围")
            if (value is Int) validateNumber(field.native, value)
            prefs.getOrPut(field.file) { linkedMapOf() }[field.native] = value
            skipped--
        }
        if (skipped > 0) notes += "已跳过 $skipped 项敏感或未支持的设置"
    }
    val library = if (search == null) emptyMap() else {
        val entries = (0 until search.length()).map {
            val word = search.get(it) as? String ?: throw BackupError("搜索历史格式错误")
            requireBackup(word.isNotBlank() && word.length <= 400)
            BackupItem(Entry(word, word), 0L)
        }.distinct()
        if (entries.size > 30) notes += "搜索历史仅保留最近 30 条"
        mapOf(Shelf.QUERY to entries.take(30))
    }
    val data = Backup(0, "", prefs, library, extras)
    requireBackup(data.hasContent(), "没有可迁移的内容")
    return Migration(data, "PiliPlus 上游格式", true, notes)
}

internal fun upstreamSettings(data: Backup) = upstreamSettings(data, withFont = false)

private fun upstreamSettings(data: Backup, withFont: Boolean): ByteArray {
    // Keep integral Dart doubles as 1.0. JSONObject.toString() would emit an int,
    // which the upstream Hive box returns without converting to double.
    val writer = StringWriter()
    JsonWriter(writer).use { json ->
        json.beginObject()
        for (box in listOf("setting", "video")) {
            json.name(box).beginObject()
            for (field in mappings.filter { it.box == box }) {
                val group = data.prefs[field.file].orEmpty()
                val value = group[field.native]
                if (field.key == "playRepeat") {
                    val order = repeatOrders.indexOfFirst { it.name == group["videoPlayOrder"] }
                    val repeat = when {
                        order >= 0 -> order
                        group["videoListCycle"] == true -> 3
                        value is Boolean -> if (value) 1 else 0
                        else -> continue
                    }
                    json.name(field.key).value(repeat.toLong())
                } else if (value != null) {
                    json.name(field.key)
                    when (value) {
                        is Boolean -> json.value(value)
                        is Int -> json.value((if (field.key == "themeMode") listOf(2, 0, 1)[value] else value).toLong())
                        is Float -> json.value(value as Number)
                        is String -> json.value(value)
                        else -> throw BackupError("设置类型不受支持")
                    }
                }
            }
            if (withFont && box == "setting") json.name("appFont").value("native/customFont")
            json.endObject()
        }
        json.endObject()
    }
    return writer.toString().toByteArray()
}

internal fun upstreamArchive(data: Backup): ByteArray {
    val files = linkedMapOf<String, ByteArray>()
    val withFont = data.extras.font?.bytes != null
    if (withFont || data.prefs.any { (file, values) -> values.keys.any { it in migratedKeys(file) } }) {
        files["setting.json"] = upstreamSettings(data, withFont)
    }
    data.library[Shelf.QUERY]?.let { items ->
        files["search.json"] = JSONArray(items.map { it.entry.id }).toString().toByteArray()
    }
    data.extras.blocks?.let { files["blacklist.json"] = JSONArray(it.map { up -> up.mid }).toString().toByteArray() }
    data.extras.replies?.let { files["reply.json"] = replyArray(it).toString().toByteArray() }
    data.extras.font?.bytes?.let { bytes ->
        files[FONT_ENTRY] = bytes
    }
    requireBackup(files.isNotEmpty(), "没有可导出的兼容数据")
    val meta = JSONObject().put("type", "data_archive").put("formatVersion", 65536)
        .put("appName", "PiliPlus").put("platform", data.device).put("files", JSONArray(files.keys.toList()))
    files["meta.json"] = meta.toString().toByteArray()
    val output = ByteArrayOutputStream()
    ZipOutputStream(output).use { zip ->
        files.forEach { (name, bytes) ->
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return output.toByteArray()
}
