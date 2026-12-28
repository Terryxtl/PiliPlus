package com.example.piliplus.nativeapp

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class BackupInteractiveTest {
    private val app get() = RuntimeEnvironment.getApplication() as TestApp

    @Test fun mergeKeepsOtherPathsAndUndoRefusesConcurrentPlayback() {
        val owner = 42L
        val db = app.library
        db.put(Shelf.HISTORY, Entry("local", "本机"), 100, owner)
        db.saveInteractive(owner, "local", "local-only")
        db.saveInteractive(owner, "incoming", "previous-branch")
        db.saveInteractive(84L, "local", "other-owner")
        val incoming = Backup(1, "phone", emptyMap(),
            mapOf(Shelf.HISTORY to listOf(BackupItem(Entry("incoming", "导入"), 500))))
        val preview = app.restorePreview(owner, incoming)
        val serialized = exportBackup(preview, BackupFormat.NATIVE)
        assertFalse(String(serialized).contains("local-only"))
        assertNull(readMigration(serialized).data.localPaths)
        val migration = Migration(incoming, "fixture")
        val merged = migration.plan(preview, BackupSelection(), RestoreMode.MERGE)
        val undo = preview.scopeOf(merged)
        assertThrows(BackupError::class.java) { app.applyBackup(merged, preview, 84L) }
        app.applyBackup(merged, preview, owner)
        assertEquals(mapOf("local" to "local-only"), db.interactivePaths(owner))
        db.saveInteractive(owner, "local", "changed")
        assertThrows(BackupError::class.java) { app.applyBackup(undo, merged, owner) }
        assertEquals("changed", db.interactive(owner, "local"))
        db.saveInteractive(owner, "local", "local-only")
        app.applyBackup(undo, merged, owner)
        assertEquals(preview.localPaths!!.paths, db.interactivePaths(owner))
        val replaced = migration.plan(preview, BackupSelection(), RestoreMode.REPLACE)
        assertThrows(BackupError::class.java) { app.applyBackup(replaced, preview, owner) { error("interrupt") } }
        assertEquals(preview.localPaths!!.paths, db.interactivePaths(owner))
        app.applyBackup(replaced, preview, owner)
        assertTrue(db.interactivePaths(owner).isEmpty())
        assertEquals("other-owner", db.interactive(84L, "local"))
    }
}
