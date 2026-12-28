package com.example.piliplus.nativeapp

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL

enum class Shelf(val label: String) {
    HISTORY("观看记录"), FAVORITE("我的收藏"), LATER("稍后再看"), FOLLOW("我的关注"),
    SERIES("追番追剧"), QUERY("搜索历史"), LOCAL("离线缓存")
}

// One connection per process. Run all calls on Dispatchers.IO.
class Library(private val db: SQLiteConnection) {
    init {
        db.execSQL("""CREATE TABLE IF NOT EXISTS items (
            shelf TEXT, id TEXT, title TEXT, image TEXT, author TEXT,
            mid TEXT, info TEXT, progress INTEGER, PRIMARY KEY (shelf,id))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS interactive_path (
            owner INTEGER NOT NULL, id TEXT NOT NULL, path TEXT NOT NULL, PRIMARY KEY(owner,id))""")
    }

    // Only backup operations need a connection spanning several statements.
    @Synchronized
    internal fun <T> backupDatabase(block: (SQLiteConnection) -> T): T = block(db)

    // Keep pre-existing rows in the guest partition. Imported files remain device resources.
    private fun key(shelf: Shelf, owner: Long): String {
        require(owner >= 0)
        return if (owner == 0L || shelf == Shelf.LOCAL) shelf.name else "$owner/${shelf.name}"
    }

    /** Uses the same connection and reentrant monitor as the shelf operations. */
    @Synchronized
    internal fun backupTransaction(write: () -> Unit) {
        db.execSQL("BEGIN IMMEDIATE")
        try {
            write()
            db.execSQL("COMMIT")
        } catch (failure: Throwable) {
            try {
                db.execSQL("ROLLBACK")
            } catch (rollback: Throwable) {
                failure.addSuppressed(rollback)
            }
            throw failure
        }
    }

    @Synchronized
    fun put(shelf: Shelf, item: Entry, position: Long = 0, owner: Long = 0) {
        db.prepare("INSERT OR REPLACE INTO items VALUES(?,?,?,?,?,?,?,?)").use { s ->
            listOf(key(shelf, owner), item.id, item.title, item.image, item.by, item.mid, item.info)
                .forEachIndexed { i, text -> s.bindText(i + 1, text) }
            s.bindLong(8, position)
            s.step()
        }
        if (shelf == Shelf.QUERY) {
            db.prepare("DELETE FROM items WHERE shelf=? AND rowid NOT IN (SELECT rowid FROM items WHERE shelf=? ORDER BY rowid DESC LIMIT 30)").use {
                it.bindText(1, key(shelf, owner))
                it.bindText(2, key(shelf, owner))
                it.step()
            }
        }
    }

    @Synchronized
    fun updateLocalPosition(id: String, position: Long) {
        db.prepare("UPDATE items SET progress=? WHERE shelf='LOCAL' AND id=?").use {
            it.bindLong(1, position)
            it.bindText(2, id)
            it.step()
        }
    }

    @Synchronized
    fun remove(shelf: Shelf, id: String? = null, owner: Long = 0) {
        if (shelf == Shelf.HISTORY) saveInteractive(owner, id, null)
        db.prepare("DELETE FROM items WHERE shelf=?" + if (id == null) "" else " AND id=?").use {
            it.bindText(1, key(shelf, owner))
            if (id != null) it.bindText(2, id)
            it.step()
        }
    }

    // Kept outside exported shelf rows. Clearing history removes the matching paths too.
    @Synchronized
    internal fun saveInteractive(owner: Long, id: String?, path: String?) {
        require(owner >= 0)
        if (path == null) {
            db.prepare("DELETE FROM interactive_path WHERE owner=?" + if (id == null) "" else " AND id=?").use {
                it.bindLong(1, owner)
                if (id != null) it.bindText(2, id)
                it.step()
            }
        } else {
            db.prepare("INSERT OR REPLACE INTO interactive_path VALUES(?,?,?)").use {
                it.bindLong(1, owner)
                it.bindText(2, requireNotNull(id))
                it.bindText(3, path)
                it.step()
            }
        }
    }

    @Synchronized
    internal fun interactivePaths(owner: Long): Map<String, String> =
        db.prepare("SELECT id, path FROM interactive_path WHERE owner=?").use { statement ->
            statement.bindLong(1, owner)
            buildMap { while (statement.step()) put(statement.getText(0), statement.getText(1)) }
        }

    @Synchronized
    internal fun interactive(owner: Long, id: String): String? =
        db.prepare("SELECT path FROM interactive_path WHERE owner=? AND id=?").use {
            it.bindLong(1, owner)
            it.bindText(2, id)
            if (it.step()) it.getText(0) else null
        }

    @Synchronized
    fun progress(shelf: Shelf, id: String, owner: Long = 0): Long? =
        db.prepare("SELECT progress FROM items WHERE shelf=? AND id=?").use {
            it.bindText(1, key(shelf, owner))
            it.bindText(2, id)
            if (it.step()) it.getLong(0) else null
        }

    @Synchronized
    fun list(shelf: Shelf, owner: Long = 0): List<Entry> =
        db.prepare("SELECT id,title,image,author,mid,info FROM items WHERE shelf=? ORDER BY rowid DESC").use {
            it.bindText(1, key(shelf, owner))
            buildList { while (it.step()) add(it.entry()) }
        }

    private fun SQLiteStatement.entry() = Entry(getText(0), getText(1), getText(2), getText(3), getText(4), getText(5))
}
