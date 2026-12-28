package com.example.piliplus.nativeapp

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
    Mapping("saveReply")
)

internal fun migratedKeys(file: String) = mappings.filter { it.file == file }.map { it.native }.toSet()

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

internal fun migrateUpstream(root: JSONObject?, search: JSONArray? = null, warnings: List<String> = emptyList()): Migration {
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
                "playRepeat" -> when (raw) {
                    0 -> false
                    1 -> true
                    2, 3, 4 -> continue
                    else -> throw BackupError("连播模式无效")
                }
                "audioPlayMode" -> if (raw == 4) continue else raw
                else -> raw
            }
            requireBackup(when (field.type) {
                "i" -> value is Int
                "s" -> value is String
                else -> value is Boolean
            }, "设置值类型错误")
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
    requireBackup(prefs.isNotEmpty() || library.isNotEmpty(), "没有可迁移的设置或搜索历史")
    return Migration(Backup(0, "", prefs, library), "PiliPlus 上游格式", true, notes)
}

internal fun upstreamSettings(data: Backup): ByteArray {
    val root = JSONObject().put("setting", JSONObject()).put("video", JSONObject())
    for (field in mappings) {
        val value = data.prefs[field.file]?.get(field.native) ?: continue
        val converted = when (field.key) {
            "themeMode" -> listOf(2, 0, 1)[value as Int]
            "playRepeat" -> if (value == true) 1 else 0
            else -> value
        }
        root.getJSONObject(field.box).put(field.key, converted)
    }
    return root.toString().toByteArray()
}

internal fun upstreamArchive(data: Backup): ByteArray {
    val files = linkedMapOf<String, ByteArray>()
    if (data.settingCount > 0) {
        if (data.prefs.any { (file, values) -> values.keys.any { it in migratedKeys(file) } }) {
            files["setting.json"] = upstreamSettings(data)
        }
    }
    data.library[Shelf.QUERY]?.let { items ->
        files["search.json"] = JSONArray(items.map { it.entry.id }).toString().toByteArray()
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
