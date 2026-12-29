package com.example.piliplus.nativeapp

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class BackupProviderTest {
    @Test fun providerCanTruncateOrDenyReadEvenAfterClose() {
        val app = RuntimeEnvironment.getApplication() as TestApp
        val file = File(app.cacheDir, "document.json")
        val uri = Uri.parse("content://backup.test/document")
        val modes = mutableListOf<String>()
        var truncate = false
        var deny = false
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun openFile(target: Uri, mode: String): ParcelFileDescriptor {
                assertEquals(uri, target)
                modes += mode
                if (mode == "r") {
                    if (deny) throw SecurityException()
                    if (truncate) file.writeText("short")
                }
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
            }
            override fun getType(uri: Uri) = "application/json"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                               selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri = error("unexpected")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = error("unexpected")
            override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = error("unexpected")
        }
        provider.attachInfo(app, android.content.pm.ProviderInfo().apply { authority = "backup.test" })
        ShadowContentResolver.registerProviderInternal("backup.test", provider)
        app.library.put(Shelf.FAVORITE, Entry("BV2", "合成文档"))
        val bytes = exportBackup(app.collectBackup(), BackupFormat.NATIVE)
        val resolver = app.contentResolver
        assertEquals(DocumentResult.VERIFIED, resolver.writeBackup(uri, bytes))
        assertEquals(listOf("wt", "r"), modes)
        assertEquals("BV2", resolver.readBackup(uri).data.library.getValue(Shelf.FAVORITE).single().entry.id)
        truncate = true
        assertThrows(BackupError::class.java) { resolver.writeBackup(uri, bytes) }
        assertTrue(file.exists())
        deny = true
        assertEquals(DocumentResult.UNVERIFIED, resolver.writeBackup(uri, bytes))
        assertThrows(SecurityException::class.java) { resolver.readBackup(uri) }
        assertTrue(resolver.persistedUriPermissions.isEmpty())
    }
}
