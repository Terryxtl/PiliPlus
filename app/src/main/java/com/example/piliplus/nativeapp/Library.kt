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
    }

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
        db.prepare("DELETE FROM items WHERE shelf=?" + if (id == null) "" else " AND id=?").use {
            it.bindText(1, key(shelf, owner))
            if (id != null) it.bindText(2, id)
            it.step()
        }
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
