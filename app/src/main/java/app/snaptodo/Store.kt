package app.snaptodo

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

data class Item(
    val id: Long = 0,
    /** content://media/… 是相册原图；file://… 是应用内的副本（分享或手动添加） */
    val image: String,
    val type: Type,
    val title: String,
    val code: String? = null,
    val amount: String? = null,
    val due: Long? = null,
    val dateOnly: Boolean = false,
    val remindAt: Long? = null,
    val done: Boolean = false,
    val created: Long = System.currentTimeMillis(),
    val text: String = "",
)

fun LocalDateTime.toMillis(): Long = atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
fun Long.toLocal(): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(this), ZoneId.systemDefault())

class Store(context: Context) : SQLiteOpenHelper(context, "snaptodo.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE items(id INTEGER PRIMARY KEY AUTOINCREMENT, image TEXT NOT NULL, type TEXT NOT NULL,
            title TEXT NOT NULL, code TEXT, amount TEXT, due INTEGER, date_only INTEGER NOT NULL,
            remind_at INTEGER, done INTEGER NOT NULL, created INTEGER NOT NULL, text TEXT NOT NULL)"""
        )
        db.execSQL("CREATE TABLE scanned(media_id INTEGER PRIMARY KEY)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun all(): List<Item> = readableDatabase.rawQuery("SELECT * FROM items", null).use { c ->
        buildList { while (c.moveToNext()) add(read(c)) }
    }

    fun get(id: Long): Item? = readableDatabase
        .rawQuery("SELECT * FROM items WHERE id=?", arrayOf(id.toString()))
        .use { c -> if (c.moveToFirst()) read(c) else null }

    fun insert(i: Item): Long = writableDatabase.insertOrThrow("items", null, values(i))
    fun update(i: Item) { writableDatabase.update("items", values(i), "id=?", arrayOf(i.id.toString())) }
    fun delete(id: Long) { writableDatabase.delete("items", "id=?", arrayOf(id.toString())) }

    fun scannedIds(): Set<Long> = readableDatabase.rawQuery("SELECT media_id FROM scanned", null).use { c ->
        buildSet { while (c.moveToNext()) add(c.getLong(0)) }
    }

    fun markScanned(mediaId: Long) {
        writableDatabase.insertWithOnConflict(
            "scanned", null, ContentValues().apply { put("media_id", mediaId) }, SQLiteDatabase.CONFLICT_IGNORE
        )
    }

    private fun values(i: Item) = ContentValues().apply {
        put("image", i.image); put("type", i.type.name); put("title", i.title)
        put("code", i.code); put("amount", i.amount); put("due", i.due)
        put("date_only", if (i.dateOnly) 1 else 0); put("remind_at", i.remindAt)
        put("done", if (i.done) 1 else 0); put("created", i.created); put("text", i.text)
    }

    private fun read(c: Cursor): Item {
        fun str(n: String) = c.getColumnIndexOrThrow(n).let { if (c.isNull(it)) null else c.getString(it) }
        fun num(n: String) = c.getColumnIndexOrThrow(n).let { if (c.isNull(it)) null else c.getLong(it) }
        return Item(
            num("id")!!, str("image")!!, Type.valueOf(str("type")!!), str("title")!!, str("code"), str("amount"),
            num("due"), num("date_only") == 1L, num("remind_at"), num("done") == 1L, num("created")!!, str("text")!!
        )
    }
}
