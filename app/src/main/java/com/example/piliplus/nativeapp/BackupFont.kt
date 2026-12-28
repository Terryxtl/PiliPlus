package com.example.piliplus.nativeapp

import android.graphics.Typeface
import android.os.Build
import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontFamily
import java.io.File
import java.nio.ByteBuffer

internal class BackupFont(val bytes: ByteArray?) {
    override fun equals(other: Any?) = other is BackupFont && bytes.contentEquals(other.bytes)
    override fun hashCode() = bytes.contentHashCode()
}

// Check the sfnt directory before handing data from a document provider to Android.
// TTC offsets are relative to the collection. Only the first face is selected.
internal fun validateFont(bytes: ByteArray) {
    fun check(ok: Boolean) = requireBackup(ok, "字体文件无效，仅支持 TTF、OTF 和 TTC")
    val data = ByteBuffer.wrap(bytes)
    check(bytes.size in 12..(16 * 1024 * 1024))
    val offset = if (data.getInt(0) == 0x74746366) {
        check(bytes.size >= 16 && data.getInt(8) in 1..256)
        data.getInt(12)
    } else 0
    check(offset in 0..bytes.size - 12)
    check(data.getInt(offset) in listOf(0x00010000, 0x4f54544f, 0x74727565))
    val count = data.getShort(offset + 4).toInt()
    check(count in 1..256 && offset + 12 + 16 * count <= bytes.size)
    val tags = hashSetOf<String>()
    repeat(count) {
        val table = offset + 12 + 16 * it
        val start = data.getInt(table + 8)
        val length = data.getInt(table + 12)
        check(start in 0..bytes.size && length in 0..bytes.size - start)
        check(tags.add(String(bytes, table, 4, Charsets.US_ASCII)))
    }
    check(tags.containsAll(listOf("head", "cmap", "maxp", "name")) &&
        tags.any { it in listOf("glyf", "CFF ", "CFF2") })
}

internal fun PiliApp.loadBackupFont(bytes: ByteArray): Typeface {
    validateFont(bytes)
    val temp = File.createTempFile("typeface-", ".otf", cacheDir)
    try {
        temp.writeBytes(bytes)
        return if (Build.VERSION.SDK_INT >= 26) Typeface.Builder(temp).build()
            ?: throw BackupError("系统无法载入此字体") else Typeface.createFromFile(temp)
    } finally {
        temp.delete()
    }
}

internal fun backupTypography(face: Typeface?): Typography {
    val base = Typography()
    if (face == null) return base
    val family = FontFamily(face)
    return base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = family),
        displayMedium = base.displayMedium.copy(fontFamily = family),
        displaySmall = base.displaySmall.copy(fontFamily = family),
        headlineLarge = base.headlineLarge.copy(fontFamily = family),
        headlineMedium = base.headlineMedium.copy(fontFamily = family),
        headlineSmall = base.headlineSmall.copy(fontFamily = family),
        titleLarge = base.titleLarge.copy(fontFamily = family),
        titleMedium = base.titleMedium.copy(fontFamily = family),
        titleSmall = base.titleSmall.copy(fontFamily = family),
        bodyLarge = base.bodyLarge.copy(fontFamily = family),
        bodyMedium = base.bodyMedium.copy(fontFamily = family),
        bodySmall = base.bodySmall.copy(fontFamily = family),
        labelLarge = base.labelLarge.copy(fontFamily = family),
        labelMedium = base.labelMedium.copy(fontFamily = family),
        labelSmall = base.labelSmall.copy(fontFamily = family)
    )
}
