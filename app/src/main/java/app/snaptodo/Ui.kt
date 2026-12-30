package app.snaptodo

import android.app.Activity
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.PersistableBundle
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun AppScreen(host: MainActivity) {
    val items by host.repo.items.collectAsState()
    var askTrash by remember { mutableStateOf<Item?>(null) }
    val trash = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) host.openId = null
    }
    val finish: (Item) -> Unit = { item ->
        host.repo.setDone(item.id, true)
        if (item.image.startsWith("content://media/")) askTrash = item else host.openId = null
    }

    val open = items.firstOrNull { it.id == host.openId }
    if (open == null) ListScreen(host, items, finish)
    else {
        BackHandler { host.openId = null }
        key(open.id) { DetailScreen(host, open, finish) }
    }

    askTrash?.let { item ->
        AlertDialog(
            onDismissRequest = { askTrash = null },
            title = { Text("已处理") },
            text = { Text("要把原截图移到系统回收站吗？") },
            confirmButton = {
                TextButton({
                    askTrash = null
                    val request = MediaStore.createTrashRequest(host.contentResolver, listOf(Uri.parse(item.image)), true)
                    trash.launch(IntentSenderRequest.Builder(request.intentSender).build())
                }) { Text("移到回收站") }
            },
            dismissButton = { TextButton({ askTrash = null; host.openId = null }) { Text("保留截图") } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ListScreen(host: MainActivity, items: List<Item>, finish: (Item) -> Unit) {
    var showDone by rememberSaveable { mutableStateOf(false) }
    val askAccess = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        host.access = host.repo.access(); host.scan()
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(host::importImage) }
    val shown = items.filter { it.done == showDone }.let { l ->
        if (showDone) l.sortedByDescending { it.created }
        else l.sortedWith(compareBy(nullsLast()) { it.due ?: it.remindAt })
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("截图待办") }, actions = {
                if (host.access != Access.NONE)
                    TextButton({ host.scan(announce = true) }, enabled = !host.busy) { Text(if (host.busy) "识别中…" else "扫描") }
            })
        },
        floatingActionButton = {
            ExtendedFloatingActionButton({
                pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }) { Text("添加图片") }
        }
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!showDone, { showDone = false }, { Text("待处理 ${items.count { !it.done }}") })
                    FilterChip(showDone, { showDone = true }, { Text("已处理") })
                }
            }
            if (host.access != Access.FULL) item {
                Card(colors = CardDefaults.cardColors(MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(Modifier.padding(16.dp)) {
                        val none = host.access == Access.NONE
                        Text(if (none) "自动识别新截图" else "现在只能看到你选中的照片", fontWeight = FontWeight.Bold)
                        Text(
                            if (none) "允许访问照片后，会自动找出取件码、账单、票券和日程。识别全在手机上完成，本应用没有联网权限。"
                            else "想自动识别新截图，需要允许访问全部照片。",
                            Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium
                        )
                        Button({ askAccess.launch(host.permissions()) }) { Text("允许访问照片") }
                    }
                }
            }
            if (shown.isEmpty()) item {
                Text(
                    if (showDone) "还没有处理过的待办" else "没有待办。截到取件码、账单或活动时间后，会出现在这里。",
                    Modifier.padding(vertical = 40.dp), color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            items(shown, key = { it.id }) { ItemCard(it, { host.openId = it.id }, { finish(it) }) }
        }
    }
}

@Composable
private fun ItemCard(item: Item, open: () -> Unit, finish: () -> Unit) {
    val overdue = !item.done && item.due != null && item.due < System.currentTimeMillis()
    ElevatedCard(open, Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Picture(item.image, 300, Modifier.size(64.dp, 88.dp).clip(RoundedCornerShape(8.dp)), ContentScale.Crop)
            Column(Modifier.weight(1f)) {
                Text(item.type.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                (item.code ?: item.amount?.let { "¥$it" })?.let {
                    Text(it, style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
                dueText(item)?.let {
                    Text(
                        if (overdue) "$it 已过" else it, style = MaterialTheme.typography.bodyMedium,
                        color = if (overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!item.done) TextButton(finish, Modifier.align(Alignment.End)) { Text("已处理") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailScreen(host: MainActivity, item: Item, finish: (Item) -> Unit) {
    val context = LocalContext.current
    var title by rememberSaveable { mutableStateOf(item.title) }
    var code by rememberSaveable { mutableStateOf(item.code.orEmpty()) }
    var askDelete by remember { mutableStateOf(false) }
    var showText by rememberSaveable { mutableStateOf(false) }
    val current by rememberUpdatedState(item)

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(item.type.label) },
            navigationIcon = { TextButton({ host.openId = null }) { Text("返回") } },
            actions = { TextButton({ askDelete = true }) { Text("删除") } }
        )
    }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedTextField(title, { title = it; host.repo.save(current.copy(title = it)) }, Modifier.fillMaxWidth(), label = { Text("要办的事") })
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    code, { code = it; host.repo.save(current.copy(code = it.ifBlank { null })) },
                    Modifier.weight(1f), label = { Text("取件码 / 号码") }, singleLine = true
                )
                if (code.isNotBlank()) TextButton({ copy(context, code) }) { Text("复制") }
            }
            item.amount?.let { Text("金额 ¥$it", style = MaterialTheme.typography.titleMedium) }
            TimeRow("时间", dueText(item), item.due, { host.repo.save(current.copy(due = it, dateOnly = false)) }) {
                host.repo.save(current.copy(due = null, dateOnly = false))
            }
            TimeRow("提醒", item.remindAt?.let(::timeText), item.remindAt, { host.repo.save(current.copy(remindAt = it)) }) {
                host.repo.save(current.copy(remindAt = null))
            }
            if (item.remindAt != null && !item.done && item.remindAt < System.currentTimeMillis())
                Text("提醒时间已过，不会再提醒", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            if (item.done) OutlinedButton({ host.repo.setDone(item.id, false) }, Modifier.fillMaxWidth()) { Text("改回待处理") }
            else Button({ finish(current) }, Modifier.fillMaxWidth()) { Text("已处理") }
            Picture(item.image, 1600, Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)), ContentScale.FillWidth)
            if (item.text.isNotBlank()) {
                TextButton({ showText = !showText }) { Text(if (showText) "收起识别文字" else "查看识别文字") }
                if (showText) SelectionContainer { Text(item.text, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
    if (askDelete) AlertDialog(
        onDismissRequest = { askDelete = false },
        title = { Text("删除这条待办？") },
        text = { Text(if (item.image.startsWith("file:")) "应用内的图片副本也会删除，相册里的原图不受影响。" else "相册里的截图会保留。") },
        confirmButton = { TextButton({ host.openId = null; host.repo.delete(item) }) { Text("删除") } },
        dismissButton = { TextButton({ askDelete = false }) { Text("取消") } }
    )
}

@Composable
private fun TimeRow(label: String, text: String?, value: Long?, set: (Long) -> Unit, clear: () -> Unit) {
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$label  ${text ?: "未设置"}", Modifier.weight(1f))
        if (value != null) TextButton(clear) { Text("清除") }
        TextButton({ pickTime(context, value?.toLocal() ?: LocalDateTime.now().plusHours(1), set) }) { Text("修改") }
    }
}

private fun pickTime(c: Context, init: LocalDateTime, done: (Long) -> Unit) {
    DatePickerDialog(c, { _, y, m, d ->
        TimePickerDialog(c, { _, h, min -> done(LocalDateTime.of(y, m + 1, d, h, min).toMillis()) }, init.hour, init.minute, true).show()
    }, init.year, init.monthValue - 1, init.dayOfMonth).show()
}

private fun copy(c: Context, text: String) {
    val clip = ClipData.newPlainText("取件码", text)
    clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    c.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

@Composable
private fun Picture(uri: String, maxSide: Int, modifier: Modifier, scale: ContentScale) {
    val context = LocalContext.current
    val state by produceState<Result<Bitmap>?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, Uri.parse(uri))) { d, info, _ ->
                    val ratio = maxSide.toFloat() / maxOf(info.size.width, info.size.height)
                    if (ratio < 1) d.setTargetSize((info.size.width * ratio).toInt().coerceAtLeast(1), (info.size.height * ratio).toInt().coerceAtLeast(1))
                }
            }
        }
    }
    val bitmap = state?.getOrNull()
    if (bitmap != null) Image(bitmap.asImageBitmap(), "截图", modifier, contentScale = scale)
    else Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant).heightIn(min = 64.dp), Alignment.Center) {
        if (state?.isFailure == true) Text("图片已不在", style = MaterialTheme.typography.labelSmall)
    }
}
