package app.snaptodo

import android.Manifest.permission.READ_EXTERNAL_STORAGE
import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.time.LocalDateTime
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions

enum class Access { FULL, PARTIAL, NONE }
data class ScanResult(val scanned: Int, val added: Int, val failed: Int)

class Repo(private val context: Context) {
    private val store = Store(context)
    private val prefs = context.getSharedPreferences("app", Context.MODE_PRIVATE)
    private val recognizer by lazy { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }
    private val scanLock = Mutex()
    private val _items = MutableStateFlow(store.all())
    val items: StateFlow<List<Item>> = _items

    private val imageDir get() = File(context.filesDir, "images").apply { mkdirs() }

    fun access(): Access {
        fun ok(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        return when {
            Build.VERSION.SDK_INT < 33 -> if (ok(READ_EXTERNAL_STORAGE)) Access.FULL else Access.NONE
            ok(READ_MEDIA_IMAGES) -> Access.FULL
            Build.VERSION.SDK_INT >= 34 && ok(READ_MEDIA_VISUAL_USER_SELECTED) -> Access.PARTIAL
            else -> Access.NONE
        }
    }

    /** 识别还没处理过的截图。第一次只看最近 7 天，免得翻出一堆旧事。 */
    suspend fun scan(): ScanResult = withContext(Dispatchers.IO) {
        scanLock.withLock {
            if (access() == Access.NONE) return@withLock ScanResult(0, 0, 0)
            val since = prefs.getLong("since", 0).takeIf { it > 0 }
                ?: (System.currentTimeMillis() / 1000 - 7 * 86400).also { prefs.edit().putLong("since", it).apply() }
            val seen = store.scannedIds()
            var added = 0; var failed = 0; var count = 0
            for ((id, seconds) in screenshots(since)) {
                if (id in seen) continue
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                try {
                    val text = recognize(uri)
                    val parsed = Parser.parse(text, (seconds * 1000).toLocal())
                    if (parsed != null && !isDuplicate(parsed)) { add(uri.toString(), parsed, text); added++ }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("SnapTodo", "识别失败 id=$id", e)
                    failed++
                }
                store.markScanned(id)
                count++
            }
            ScanResult(count, added, failed)
        }
    }

    /** 手动添加或分享进来的图片：先存一份副本，没识别出内容也建一条，让用户自己填。 */
    suspend fun import(uri: Uri): Long = withContext(Dispatchers.IO) {
        val file = File(imageDir, "${UUID.randomUUID()}.img")
        try {
            (context.contentResolver.openInputStream(uri) ?: error("打不开图片")).use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val text = recognize(Uri.fromFile(file))
            val parsed = Parser.parse(text, LocalDateTime.now())
                ?: Parsed(Type.OTHER, text.lines().firstOrNull { line -> line.count { it.isLetter() } >= 4 }?.trim()?.take(40) ?: "未命名")
            add(Uri.fromFile(file).toString(), parsed, text)
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    private fun add(image: String, p: Parsed, text: String): Long {
        val remind = Parser.defaultReminder(p, LocalDateTime.now())?.toMillis()
        val item = Item(0, image, p.type, p.title, p.code, p.amount, p.due?.toMillis(), p.dateOnly, remind, text = text)
        val saved = item.copy(id = store.insert(item))
        Reminders.schedule(context, saved)
        refresh()
        return saved.id
    }

    private fun isDuplicate(p: Parsed) = store.all().any {
        !it.done && it.type == p.type &&
            if (p.code != null) it.code == p.code else it.title == p.title && it.due == p.due?.toMillis()
    }

    fun get(id: Long) = store.get(id)

    fun save(item: Item) {
        store.update(item)
        Reminders.schedule(context, item)
        refresh()
    }

    fun setDone(id: Long, done: Boolean) { store.get(id)?.let { save(it.copy(done = done)) } }

    fun delete(item: Item) {
        Reminders.cancel(context, item.id)
        store.delete(item.id)
        val uri = Uri.parse(item.image)
        if (uri.scheme == "file") uri.path?.let { File(it).delete() }
        refresh()
    }

    fun rescheduleAll() = store.all().forEach { Reminders.schedule(context, it) }

    private fun refresh() { _items.value = store.all() }

    private fun screenshots(since: Long): List<Pair<Long, Long>> {
        val m = MediaStore.Images.Media.RELATIVE_PATH
        val n = MediaStore.Images.Media.DISPLAY_NAME
        val where = "${MediaStore.Images.Media.DATE_ADDED}>=? AND " +
            "($m LIKE '%screenshot%' OR $m LIKE '%截屏%' OR $m LIKE '%截图%' OR $n LIKE 'screenshot%' OR $n LIKE '截屏%')"
        return context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_ADDED),
            where, arrayOf(since.toString()), "${MediaStore.Images.Media.DATE_ADDED} ASC"
        )?.use { c -> buildList { while (c.moveToNext()) add(c.getLong(0) to c.getLong(1)) } }.orEmpty()
    }

    private suspend fun recognize(uri: Uri): String {
        val image = InputImage.fromFilePath(context, uri)
        val result = suspendCancellableCoroutine<Text> { cont ->
            recognizer.process(image)
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resumeWithException(it) }
        }
        return joinRows(result)
    }

    /** 识别结果按块分组，左右两栏会被拆开；这里按高度拼回同一行，「取件码」和号码才能挨着。 */
    private fun joinRows(t: Text): String {
        val rows = mutableListOf<MutableList<Text.Line>>()
        t.textBlocks.flatMap { it.lines }.filter { it.boundingBox != null }
            .sortedBy { it.boundingBox!!.centerY() }
            .forEach { line ->
                val box = line.boundingBox!!
                val last = rows.lastOrNull()?.first()?.boundingBox
                if (last != null && kotlin.math.abs(last.centerY() - box.centerY()) < minOf(last.height(), box.height()) / 2) {
                    rows.last() += line
                } else rows += mutableListOf(line)
            }
        return rows.joinToString("\n") { r -> r.sortedBy { it.boundingBox!!.left }.joinToString(" ") { it.text } }
    }
}
