package com.sm.app

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.AtomicFile
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

class MainActivity : ComponentActivity() {
    private var sharedText by mutableStateOf("")
    private fun receive(value: Intent?) {
        if (value?.action == Intent.ACTION_SEND && value.type == "text/plain")
            sharedText = value.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        receive(intent)
        val repository = SuperMemoRepository(filesDir)
        val loaded = runCatching { repository.load() }
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) {
            AppHost(repository, loaded, sharedText) { sharedText = ""; intent?.removeExtra(Intent.EXTRA_TEXT) }
        } } }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receive(intent)
    }
}

@Composable
private fun AppHost(repository: SuperMemoRepository, loaded: Result<StoreData>, incoming: String, consumed: () -> Unit) {
    var data by remember { mutableStateOf(loaded.getOrNull()) }
    var generation by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf("") }
    val loadError = loaded.exceptionOrNull()?.message.orEmpty()
    fun restored(next: StoreData) { generation++; data = next }
    key(generation) {
        val expectedGeneration = generation
        val state = data
        if (state == null) {
            Column(Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("学习数据读取失败", style = MaterialTheme.typography.headlineSmall)
                Text("已停止普通写入，原文件仍被保留。可以选择备份恢复；恢复前会保存当前文件的原始字节。")
                Text(loadError)
                BackupTools(repository, null, ::restored)
            }
        } else {
            SuperMemoApp(state, incoming, consumed, commit = { transform ->
                if (expectedGeneration != generation) false else try {
                    val latest = data ?: error("数据尚未读取")
                    val next = transform(latest)
                    if (next != latest) { repository.save(next); data = next }
                    true
                } catch (failure: Exception) { error = "保存失败，未提交本次修改：${failure.message}"; false }
            }, backupTools = { BackupTools(repository, data, ::restored) })
        }
    }
    if (error.isNotBlank()) AlertDialog(onDismissRequest = { error = "" }, title = { Text("错误") }, text = { Text(error) },
        confirmButton = { TextButton(onClick = { error = "" }) { Text("确定") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SuperMemoApp(state: StoreData, incoming: String, consumed: () -> Unit,
                 commit: ((StoreData) -> StoreData) -> Boolean, backupTools: @Composable () -> Unit) {
    val data = state.elements
    var tab by remember { mutableStateOf(0) }
    var folder by remember { mutableStateOf<Long?>(null) }
    var opened by remember { mutableStateOf<Long?>(null) }
    var draft by remember { mutableStateOf<SmElement?>(null) }
    var deleting by remember { mutableStateOf<SmElement?>(null) }
    var search by remember { mutableStateOf("") }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var completed by remember { mutableStateOf(0) }
    var notice by remember { mutableStateOf("") }
    var showHistory by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    fun create(type: String, parent: Long? = folder, content: String = "", answer: String = "") {
        val timestamp = System.currentTimeMillis()
        val id = try { nextElementId(state, timestamp) } catch (failure: Exception) {
            notice = "无法分配新条目编号：${failure.message}"
            return
        }
        draft = SmElement(id, type, content, answer, parentId = parent, createdAt = timestamp, updatedAt = timestamp)
    }
    fun updateReading(id: Long, transform: (ReadingState) -> ReadingState): Boolean = commit { latest ->
        latest.copy(readingStates = latest.readingStates.map { if (it.elementId == id) transform(it) else it })
    }
    LaunchedEffect(incoming) { if (incoming.isNotBlank()) { create("TOPIC", null, incoming); consumed() } }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    val due = data.filter { it.type == "ITEM" && it.nextReviewTime <= now }.sortedByDescending { it.priority }
    val readingMap = state.readingStates.associateBy { it.elementId }
    val reading = data.filter { it.type == "TOPIC" && readingMap[it.id]?.let { r -> !r.completed && r.availableAt <= now } == true }.sortedByDescending { it.priority }
    val current = data.firstOrNull { it.id == opened }
    BackHandler(current != null || (tab == 1 && folder != null) || showHistory) {
        if (showHistory) showHistory = false else if (current != null) opened = null else folder = data.firstOrNull { it.id == folder }?.parentId
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text(when { showHistory -> "复习历史"; current?.type == "ITEM" -> "记忆复习"; current != null -> "文章阅读"; else -> listOf("今日学习", "知识库", "渐进阅读", "记忆复习", "我的")[tab] }) },
            navigationIcon = { if (current != null || showHistory || (tab == 1 && folder != null)) TextButton(onClick = {
                if (showHistory) showHistory = false else if (current != null) opened = null else folder = data.firstOrNull { it.id == folder }?.parentId
            }) { Text("返回") } })
    }, bottomBar = {
        if (current == null && !showHistory) NavigationBar {
            listOf("今日", "知识库", "阅读", "复习", "我的").forEachIndexed { i, label ->
                NavigationBarItem(selected = tab == i, onClick = { tab = i; notice = "" }, icon = { Text(listOf("◷", "▤", "▧", "✓", "○")[i]) }, label = { Text(label) })
            }
        }
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (showHistory) {
                HistoryView(state)
            } else if (current != null) {
                key(current.id) {
                    var reveal by remember { mutableStateOf(false) }
                    var submitted by remember { mutableStateOf(false) }
                    val startedAt = remember { SystemClock.elapsedRealtime() }
                    val source = data.firstOrNull { it.id == current.parentId && it.type != "FOLDER" }
                    Row {
                        Text("优先级 ${current.priority}", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                        if (source != null) TextButton(onClick = { opened = source.id; notice = "" }) { Text("查看原文 ›") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { draft = current }) { Text("编辑") }
                        TextButton(onClick = {
                            val full = (if (current.title.isNotBlank()) current.title + "\n" else "") + current.content +
                                (if (current.answer.isNotBlank()) "\n答案：${current.answer}" else "") + (source?.let { "\n原文：${it.content}" } ?: "")
                            clipboard.setText(AnnotatedString(full)); notice = "已复制，可粘贴到AI"
                        }) { Text("复制给AI") }
                        TextButton(onClick = { deleting = current }) { Text("删除") }
                    }
                    if (notice.isNotBlank()) Text(notice, style = MaterialTheme.typography.labelSmall)
                    if (current.type == "ITEM") {
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            SelectionContainer { Text(current.content, style = MaterialTheme.typography.headlineSmall) }
                            if (reveal) { HorizontalDivider(); SelectionContainer { Text(current.answer, style = MaterialTheme.typography.titleLarge) } }
                        }
                        if (!reveal) Button(onClick = { reveal = true }, modifier = Modifier.fillMaxWidth()) { Text("显示答案") }
                        else {
                            Text("选择记忆程度 · 下次复习间隔")
                            ScoreButtons(current, !submitted) { q ->
                                if (!submitted) {
                                    submitted = true
                                    val at = System.currentTimeMillis()
                                    if (commit { latest -> recordReview(latest, current.id, q, at, SystemClock.elapsedRealtime() - startedAt) }) {
                                        completed++
                                        opened = due.firstOrNull { it.id != current.id }?.id
                                        tab = 3
                                        notice = if (opened == null) "本轮复习完成" else ""
                                    } else submitted = false
                                }
                            }
                        }
                    } else {
                        val position = readingMap.getValue(current.id)
                        Reader(current, position, Modifier.weight(1f), onPosition = { offset, progress ->
                            commit { latest ->
                                if (latest.elements.firstOrNull { it.id == current.id }?.content != current.content) latest
                                else latest.copy(readingStates = latest.readingStates.map { if (it.elementId == current.id) it.copy(scrollOffset = offset, progress = progress) else it })
                            }
                        }, create = { type, text, answer -> create(type, current.id, text, answer) }, onFinish = {
                            if (updateReading(current.id) { it.copy(completed = !it.completed) }) {
                                if (!position.completed) { opened = reading.firstOrNull { it.id != current.id }?.id; tab = 2; notice = "已标记阅读完成" }
                            }
                        }, onPostpone = { days ->
                            if (updateReading(current.id) { it.copy(availableAt = System.currentTimeMillis() + days * 86400000L, completed = false) }) {
                                opened = reading.firstOrNull { it.id != current.id }?.id; tab = 2; notice = "已延后阅读"
                            }
                        }, previous = reading.indexOfFirst { it.id == current.id }.let { if (it > 0) reading[it - 1].id else null },
                            next = reading.indexOfFirst { it.id == current.id }.let { if (it >= 0 && it + 1 < reading.size) reading[it + 1].id else null },
                            open = { opened = it; notice = "" })
                    }
                }
            } else when (tab) {
                0 -> {
                    Text("学习概览", style = MaterialTheme.typography.headlineSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("待复习" to due.size, "待读" to reading.size, "本次完成" to completed).forEach { (label, n) ->
                            Card(Modifier.weight(1f)) { Column(Modifier.padding(12.dp)) { Text(n.toString(), style = MaterialTheme.typography.headlineMedium); Text(label) } }
                        }
                    }
                    Button(onClick = { tab = 3; opened = due.firstOrNull()?.id }, modifier = Modifier.fillMaxWidth()) { Text("开始复习") }
                    OutlinedButton(onClick = { tab = 2; opened = reading.firstOrNull()?.id }, modifier = Modifier.fillMaxWidth()) { Text("继续阅读") }
                    Text("快捷录入", style = MaterialTheme.typography.titleMedium)
                    Button(onClick = { create("TOPIC", null) }, modifier = Modifier.fillMaxWidth()) { Text("＋ 导入文章") }
                    OutlinedButton(onClick = { create("ITEM", null) }, modifier = Modifier.fillMaxWidth()) { Text("＋ 创建问答卡片") }
                }
                1 -> {
                    Text(data.firstOrNull { it.id == folder }?.content ?: "全部知识", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(search, { search = it }, label = { Text("全局搜索") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row {
                        TextButton(onClick = { create("FOLDER") }) { Text("＋ 文件夹") }
                        TextButton(onClick = { create("TOPIC") }) { Text("＋ 文章") }
                        TextButton(onClick = { create("ITEM") }) { Text("＋ 卡片") }
                    }
                    val entries = data.filter { if (search.isBlank()) it.parentId == folder else it.content.contains(search, true) || it.answer.contains(search, true) || it.title.contains(search, true) }.sortedBy { it.type != "FOLDER" }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(entries, key = { it.id }) { e -> EntryRow(e, readingMap[e.id], { if (e.type == "FOLDER") { folder = e.id; search = "" } else opened = e.id }, { draft = e }, { deleting = e }) }
                    }
                }
                2, 3 -> {
                    val entries = if (tab == 2) reading else due
                    Text("当前到期 ${entries.size} 项")
                    if (notice.isNotBlank()) Text(notice)
                    if (entries.isEmpty()) Text("当前没有到期内容，可在知识库中查看全部资料。")
                    else Button(onClick = { opened = entries.first().id }, modifier = Modifier.fillMaxWidth()) { Text("开始学习") }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(entries, key = { it.id }) { e -> EntryRow(e, readingMap[e.id], { opened = e.id }, { draft = e }, { deleting = e }) }
                    }
                }
                else -> Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("SuperMemo 2.2 · 本地知识统计", style = MaterialTheme.typography.titleLarge)
                    Text("文章及摘录：${data.count { it.type == "TOPIC" }} · 卡片：${data.count { it.type == "ITEM" }} · 文件夹：${data.count { it.type == "FOLDER" }}")
                    Text("算法：SM-2 · 六级评分 · 忘记后10分钟重学")
                    Text("真实复习事件：${state.reviewEvents.size} 次\n开始记录：${formatTime(state.historyStartedAt)}\n升级前的逐次复习历史未知，不会补造。")
                    OutlinedButton(onClick = { showHistory = true }) { Text("查看完整复习历史") }
                    HorizontalDivider()
                    backupTools()
                }
            }
        }
    }
    draft?.let { e -> key(e.id) {
        var content by remember { mutableStateOf(e.content) }
        var answer by remember { mutableStateOf(e.answer) }
        var title by remember { mutableStateOf(e.title) }
        var priority by remember { mutableStateOf(e.priority.toFloat()) }
        AlertDialog(onDismissRequest = { draft = null }, title = { Text(when (e.type) { "FOLDER" -> "文件夹"; "ITEM" -> "问答卡片"; else -> "文章或摘录" }) }, text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (e.type == "TOPIC") OutlinedTextField(title, { title = it }, label = { Text("文章标题（可选）") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(content, { content = it }, label = { Text(when (e.type) { "ITEM" -> "问题"; "FOLDER" -> "名称"; else -> "正文" }) }, modifier = Modifier.fillMaxWidth(), maxLines = 8)
                if (e.type == "ITEM") OutlinedTextField(answer, { answer = it }, label = { Text("答案") }, modifier = Modifier.fillMaxWidth(), maxLines = 6)
                if (e.type != "FOLDER") { Text("优先级 ${priority.roundToInt()}"); Slider(priority, { priority = it }, valueRange = 0f..100f) }
            }
        }, confirmButton = { Button(enabled = content.isNotBlank() && (e.type != "ITEM" || answer.isNotBlank()), onClick = {
            val edited = e.copy(content = content.trim(), answer = answer.trim(), title = title.trim(), priority = priority.roundToInt(), updatedAt = System.currentTimeMillis())
            if (commit { latest ->
                val existing = latest.elements.firstOrNull { it.id == e.id }
                val elements = if (existing != null) latest.elements.map { if (it.id == e.id) edited else it } else latest.elements + edited
                val positions = if (e.type != "TOPIC") latest.readingStates else if (existing == null)
                    latest.readingStates + ReadingState(e.id, e.nextReviewTime)
                else latest.readingStates.map { if (it.elementId == e.id && existing.content != edited.content) it.copy(scrollOffset = 0, progress = 0.0, completed = false) else it }
                latest.copy(elements = elements, readingStates = positions)
            }) draft = null
        }) { Text("保存") } }, dismissButton = { TextButton(onClick = { draft = null }) { Text("取消") } })
    } }
    deleting?.let { e -> AlertDialog(onDismissRequest = { deleting = null }, title = { Text("确认删除") },
        text = { Text("仅删除当前条目，下级内容将移至其上级。已记录的复习事件会保留。") }, confirmButton = {
            Button(onClick = {
                if (commit { latest -> latest.copy(elements = latest.elements.filterNot { it.id == e.id }.map { if (it.parentId == e.id) it.copy(parentId = e.parentId) else it },
                        readingStates = latest.readingStates.filterNot { it.elementId == e.id }, algorithmStates = latest.algorithmStates.filterNot { it.cardId == e.id }) }) {
                    if (opened == e.id) opened = null
                    if (folder == e.id) folder = e.parentId
                    deleting = null
                }
            }) { Text("删除") }
        }, dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } }) }
}

@Composable
private fun Reader(element: SmElement, position: ReadingState, modifier: Modifier,
                   onPosition: (Int, Double) -> Unit, create: (String, String, String) -> Unit,
                   onFinish: () -> Unit, onPostpone: (Int) -> Unit, previous: Long?, next: Long?, open: (Long) -> Unit) {
    var fontSize by remember { mutableStateOf(18) }
    var lineSpacing by remember { mutableStateOf(1.6f) }
    var postpone by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(element.title.ifBlank { "未命名文章" }, maxLines = 2, style = MaterialTheme.typography.titleLarge)
        key(element.content) {
            val scroll = rememberScrollState(position.scrollOffset)
            var selection by remember { mutableStateOf(TextFieldValue(element.content)) }
            val latestPosition by rememberUpdatedState(onPosition)
            val owner = LocalContext.current as LifecycleOwner
            fun progress(): Double = when (scroll.maxValue) { Int.MAX_VALUE -> position.progress; 0 -> 1.0; else -> (scroll.value.toDouble() / scroll.maxValue).coerceIn(0.0, 1.0) }
            fun flush() { if (scroll.maxValue != Int.MAX_VALUE) latestPosition(scroll.value, progress()) }
            LaunchedEffect(scroll) {
                snapshotFlow { scroll.value to scroll.maxValue }.collectLatest {
                    delay(500)
                    flush()
                }
            }
            DisposableEffect(scroll, owner) {
                val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) flush() }
                owner.lifecycle.addObserver(observer)
                onDispose { owner.lifecycle.removeObserver(observer); flush() }
            }
            Row {
                Text("${if (position.completed) "已读完" else "阅读中"} · ${(progress() * 100).roundToInt()}%", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                TextButton(onClick = { fontSize = if (fontSize == 22) 16 else fontSize + 2 }) { Text("字号 $fontSize") }
                TextButton(onClick = { lineSpacing = if (lineSpacing > 1.7f) 1.4f else lineSpacing + 0.2f }) { Text("行距") }
            }
            LinearProgressIndicator(progress = { progress().toFloat() }, modifier = Modifier.fillMaxWidth())
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
                BasicTextField(value = selection, onValueChange = { selection = it.copy(text = element.content) }, readOnly = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface, fontSize = fontSize.sp, lineHeight = (fontSize * lineSpacing).sp),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp))
            }
            val range = selection.selection
            val start = range.min.coerceIn(0, element.content.length)
            val end = range.max.coerceIn(start, element.content.length)
            val chosen = element.content.substring(start, end)
            Text(if (chosen.isBlank()) "长按正文选中文字，可生成摘录或挖空卡片" else "已选 ${chosen.length} 字", style = MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = chosen.isNotBlank(), onClick = { create("TOPIC", chosen, "") }, modifier = Modifier.weight(1f)) { Text("生成摘录") }
                Button(enabled = chosen.isNotBlank(), onClick = {
                    create("ITEM", element.content.substring(max(0, start - 100), start) + "[…]" + element.content.substring(end, minOf(element.content.length, end + 100)), chosen)
                }, modifier = Modifier.weight(1f)) { Text("挖空制卡") }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(enabled = previous != null, onClick = { previous?.let(open) }) { Text("上一篇") }
            TextButton(onClick = { postpone = true }) { Text("延后") }
            TextButton(onClick = onFinish) { Text(if (position.completed) "重新阅读" else "完成") }
            TextButton(enabled = next != null, onClick = { next?.let(open) }) { Text("下一篇") }
        }
    }
    if (postpone) AlertDialog(onDismissRequest = { postpone = false }, title = { Text("下次阅读时间") }, text = {
        Column { listOf(1, 3, 7, 30).forEach { days -> TextButton(onClick = { postpone = false; onPostpone(days) }) { Text("${days}天后") } } }
    }, confirmButton = { TextButton(onClick = { postpone = false }) { Text("取消") } })
}

@Composable
private fun HistoryView(state: StoreData) {
    Text("从 ${formatTime(state.historyStartedAt)} 开始记录，共 ${state.reviewEvents.size} 次。旧版逐次记录未知。")
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(state.reviewEvents.sortedByDescending { it.reviewedAt }, key = { it.eventId }) { event ->
            Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val card = state.elements.firstOrNull { it.id == event.cardId }
                Text(event.cardContent, maxLines = 2, style = MaterialTheme.typography.titleSmall)
                if (card == null) Text("原卡片已删除 · 历史保留", style = MaterialTheme.typography.labelSmall)
                Text("${formatTime(event.reviewedAt)} · 评分 ${event.quality}/5")
                Text("间隔 ${event.before.intervalDays} → ${event.after.intervalDays} 天；重复 ${event.before.repetitions} → ${event.after.repetitions}")
                Text("难度系数 ${event.before.easeFactor} → ${event.after.easeFactor}")
                Text("下次复习：${formatTime(event.after.nextReviewTime)}")
                Text("实际距上次：${event.elapsedMs?.let { "${it / 1000} 秒" } ?: "未知"} · 打开至评分：${event.durationMs?.let { "${it / 1000} 秒" } ?: "未知"}")
                Text("${event.algorithmId} / ${event.algorithmVersion}\n事件 ${event.eventId}", style = MaterialTheme.typography.labelSmall)
            } }
        }
    }
}

@Composable
private fun BackupTools(repository: SuperMemoRepository, data: StoreData?, restored: (StoreData) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<StoreData?>(null) }
    var pendingLabel by remember { mutableStateOf("") }
    var exportText by remember { mutableStateOf<String?>(null) }
    var backups by remember { mutableStateOf<List<File>>(emptyList()) }
    var showBackups by remember { mutableStateOf(false) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val text = exportText
        exportText = null
        if (uri != null && text != null) scope.launch {
            busy = true
            message = runCatching { withContext(Dispatchers.IO) {
                val bytes = text.toByteArray(Charsets.UTF_8)
                require(bytes.size <= SuperMemoRepository.MAX_BACKUP_BYTES) { "备份超过32MiB，未导出" }
                (context.contentResolver.openOutputStream(uri, "wt") ?: error("无法打开目标文件")).use { it.write(bytes); it.flush() }
                val verified = (context.contentResolver.openInputStream(uri) ?: error("无法回读目标文件")).use { SuperMemoRepository.readUtf8(it) }
                require(verified == text) { "导出后的内容不一致" }
                StoreCodec.decodeBackup(verified)
            }; "备份已导出，并已回读校验。" }.getOrElse { "导出未确认成功：${it.message}。请勿依赖该文件作为有效备份。" }
            busy = false
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            runCatching { withContext(Dispatchers.IO) {
                val text = (context.contentResolver.openInputStream(uri) ?: error("无法读取所选文件")).use { SuperMemoRepository.readUtf8(it) }
                StoreCodec.decodeBackup(text)
            } }.onSuccess { pending = it; pendingLabel = "所选文件"; message = "" }.onFailure { message = "未恢复，原数据未变：${it.message}" }
            busy = false
        }
    }
    Text("本地备份与恢复", style = MaterialTheme.typography.titleMedium)
    Text("新备份含 SHA-256 完整性校验。也支持旧版 JSON，旧文件只能验证结构。恢复会替换全部资料和复习历史，恢复前自动保存当前数据。")
    Button(enabled = !busy && data != null, onClick = {
        try {
            exportText = StoreCodec.backup(data!!)
            exportLauncher.launch("SuperMemo-2.2-${System.currentTimeMillis()}.json")
        } catch (e: Exception) { message = "无法生成备份：${e.message}" }
    }, modifier = Modifier.fillMaxWidth()) { Text("导出完整备份") }
    OutlinedButton(enabled = !busy, onClick = { importLauncher.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth()) { Text("从文件恢复") }
    OutlinedButton(enabled = !busy, onClick = {
        runCatching { repository.safetyBackups() }.onSuccess { backups = it; showBackups = true }.onFailure { message = "读取自动备份失败：${it.message}" }
    }, modifier = Modifier.fillMaxWidth()) { Text("查看恢复前／迁移前自动备份") }
    if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("正在处理，请稍候…") }
    if (message.isNotBlank()) Text(message)
    if (showBackups) AlertDialog(onDismissRequest = { showBackups = false }, title = { Text("自动安全备份") }, text = {
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
            if (backups.isEmpty()) item { Text("暂无自动备份") }
            items(backups) { file -> TextButton(onClick = {
                scope.launch {
                    busy = true
                    runCatching { withContext(Dispatchers.IO) { repository.readSafetyBackup(file) } }
                        .onSuccess { pending = it; pendingLabel = file.name; showBackups = false }
                        .onFailure { message = "该备份无法恢复：${it.message}"; showBackups = false }
                    busy = false
                }
            }, enabled = !busy) { Text(file.name) } }
        }
    }, confirmButton = { TextButton(onClick = { showBackups = false }) { Text("关闭") } })
    pending?.let { candidate -> AlertDialog(onDismissRequest = { if (!busy) pending = null }, title = { Text("确认替换全部数据") }, text = {
        Text("来源：$pendingLabel\n已通过格式验证；若文件带校验码，也已验证校验码。\n条目 ${candidate.elements.size}，复习事件 ${candidate.reviewEvents.size}。\n现有条目 ${data?.elements?.size ?: "无法读取"}，复习事件 ${data?.reviewEvents?.size ?: "无法读取"}。\n\n先自动备份当前文件，再原子替换。恢复旧版 JSON 不会生成过去的复习事件。")
    }, confirmButton = { Button(enabled = !busy, onClick = {
        // Keep disk commit and UI publication in the same main-thread turn. A cancellable
        // composition coroutine must not leave an old UI after a committed disk restore.
        busy = true
        runCatching { repository.restore(candidate) }.onSuccess {
            pending = null
            restored(it)
        }.onFailure { message = "恢复失败：${it.message}"; pending = null }
        busy = false
    }) { Text("备份当前数据并恢复") } }, dismissButton = { TextButton(enabled = !busy, onClick = { pending = null }) { Text("取消") } }) }
}

private fun formatTime(time: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(time))

@Composable
private fun EntryRow(e: SmElement, reading: ReadingState?, open: () -> Unit, edit: () -> Unit, delete: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = open)) {
        Column(Modifier.padding(12.dp)) {
            Text(when (e.type) { "FOLDER" -> "文件夹"; "ITEM" -> "记忆卡片"; else -> if (reading?.completed == true) "阅读已完成" else "阅读资料" }, style = MaterialTheme.typography.labelMedium)
            Text(e.title.ifBlank { e.content }, maxLines = 3, style = MaterialTheme.typography.bodyLarge)
            if (reading != null) Text("阅读进度 ${(reading.progress * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall)
            Row {
                TextButton(onClick = open) { Text(if (e.type == "FOLDER") "进入" else if (e.type == "ITEM") "复习" else "全屏阅读") }
                TextButton(onClick = edit) { Text("编辑") }
                TextButton(onClick = delete) { Text("删除") }
            }
        }
    }
}

@Composable
private fun ScoreButtons(e: SmElement, enabled: Boolean, score: (Int) -> Unit) {
    val labels = listOf("完全忘记", "错误", "困难", "勉强正确", "正确", "轻松正确")
    for (row in 0..1) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (q in row * 3..row * 3 + 2) {
            val preview = runCatching { review(e, q) }.getOrNull()
            OutlinedButton(enabled = enabled && preview != null, onClick = { score(q) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) {
                Column { Text(labels[q], style = MaterialTheme.typography.labelSmall); Text(if (preview == null) "数值超限" else if (q < 3) "10分钟" else "${preview.intervalDays}天", style = MaterialTheme.typography.labelSmall) }
            }
        }
    }
}

/** The first ten fields deliberately retain the 2.1 names and meanings. */
data class SmElement(
    val id: Long,
    val type: String,
    val content: String,
    val answer: String = "",
    val priority: Int = 50,
    val repetitions: Int = 0,
    val intervalDays: Int = 0,
    val easeFactor: Double = 2.5,
    val nextReviewTime: Long = System.currentTimeMillis(),
    val parentId: Long? = null,
    val title: String = "",
    val createdAt: Long? = null,
    val updatedAt: Long? = null,
    val lastReviewAt: Long? = null
)

/** Reading availability and completion never change a card's review schedule. */
data class ReadingState(
    val elementId: Long,
    val availableAt: Long,
    val completed: Boolean = false,
    val scrollOffset: Int = 0,
    val progress: Double = 0.0
)

data class ScheduleSnapshot(
    val repetitions: Int,
    val intervalDays: Int,
    val easeFactor: Double,
    val nextReviewTime: Long,
    val lastReviewAt: Long?
)

/** Append-only factual record. It survives editing or deletion of the live card. */
data class ReviewEvent(
    val eventId: String,
    val cardId: Long,
    val reviewedAt: Long,
    val quality: Int,
    val durationMs: Long?,
    val elapsedMs: Long?,
    val before: ScheduleSnapshot,
    val after: ScheduleSnapshot,
    val algorithmId: String = "SM-2",
    val algorithmVersion: String = "2.1-compatible",
    val cardContent: String = "",
    val cardAnswer: String = "",
    val cardTitle: String = ""
)

/** Extension rows, not invented FSRS states. Empty until a real engine writes them. */
data class AlgorithmState(
    val cardId: Long,
    val algorithmId: String,
    val algorithmVersion: String,
    val stateJson: String = "{}",
    val updatedAt: Long? = null
)

/** A prediction belongs to the algorithm/version that actually produced it. */
data class AlgorithmPrediction(
    val predictionId: String,
    val cardId: Long,
    val algorithmId: String,
    val algorithmVersion: String,
    val predictedAt: Long,
    val reviewEventId: String? = null,
    val recallProbability: Double? = null,
    val intervalDays: Double? = null
)

data class StoreData(
    val elements: List<SmElement> = emptyList(),
    val readingStates: List<ReadingState> = emptyList(),
    val reviewEvents: List<ReviewEvent> = emptyList(),
    val algorithmStates: List<AlgorithmState> = emptyList(),
    val predictions: List<AlgorithmPrediction> = emptyList(),
    /** Time when complete event recording starts, not an inferred first review. */
    val historyStartedAt: Long = System.currentTimeMillis()
)

fun SmElement.scheduleSnapshot() = ScheduleSnapshot(repetitions, intervalDays, easeFactor, nextReviewTime, lastReviewAt)

/** Retained history reserves deleted card IDs, including when the device clock moves back. */
fun nextElementId(data: StoreData, now: Long = System.currentTimeMillis()): Long {
    require(now >= 0) { "创建时间无效" }
    val used = sequenceOf(
        data.elements.asSequence().map { it.id },
        data.reviewEvents.asSequence().map { it.cardId },
        data.predictions.asSequence().map { it.cardId }
    ).flatten().maxOrNull() ?: 0L
    return max(now, Math.addExact(used, 1L))
}

/** Exactly the six-grade SM-2 scheduling rules used by the accepted 2.1 UI. */
fun review(e: SmElement, q: Int, now: Long = System.currentTimeMillis()): SmElement {
    require(q in 0..5) { "评分必须在 0 到 5 之间" }
    require(now >= 0) { "复习时间无效" }
    val interval = if (q < 3) 0 else when (e.repetitions) {
        0 -> 1
        1 -> 6
        else -> max(1, (e.intervalDays * e.easeFactor).roundToInt())
    }
    val ef = max(1.3, e.easeFactor + 0.1 - (5 - q) * (0.08 + (5 - q) * 0.02))
    return e.copy(
        repetitions = if (q < 3) 0 else Math.addExact(e.repetitions, 1),
        intervalDays = interval,
        easeFactor = ef,
        nextReviewTime = Math.addExact(now, if (q < 3) 600000L else interval * 86400000L),
        updatedAt = now,
        lastReviewAt = now
    )
}

/** Schedule and history are returned together and must be persisted in one transaction. */
fun recordReview(
    data: StoreData,
    cardId: Long,
    q: Int,
    reviewedAt: Long,
    durationMs: Long? = null
): StoreData {
    require(durationMs == null || durationMs >= 0) { "复习用时无效" }
    val before = data.elements.singleOrNull { it.id == cardId && it.type == "ITEM" }
        ?: throw IllegalArgumentException("复习卡片不存在或类型不正确")
    val after = review(before, q, reviewedAt)
    val elapsed = before.lastReviewAt?.takeIf { it <= reviewedAt }?.let { reviewedAt - it }
    val event = ReviewEvent(
        eventId = UUID.randomUUID().toString(), cardId = cardId, reviewedAt = reviewedAt,
        quality = q, durationMs = durationMs, elapsedMs = elapsed,
        before = before.scheduleSnapshot(), after = after.scheduleSnapshot(),
        cardContent = before.content, cardAnswer = before.answer, cardTitle = before.title
    )
    return data.copy(
        elements = data.elements.map { if (it.id == cardId) after else it },
        reviewEvents = data.reviewEvents + event
    ).also(StoreCodec::validate)
}

object StoreCodec {
    const val SCHEMA_VERSION = 22
    private const val BACKUP_FORMAT = "supermemo-backup"
    private const val BACKUP_VERSION = 1

    fun decode(text: String, now: Long = System.currentTimeMillis()): StoreData {
        require(now >= 0) { "迁移时间无效" }
        return when (val root = parseRoot(text)) {
            is JSONArray -> migrateLegacy(root, now)
            is JSONObject -> decodeStore(root)
            else -> throw IllegalArgumentException("数据文件必须是 JSON 数组或对象")
        }.also(::validate)
    }

    fun encode(data: StoreData): String {
        validate(data)
        return JSONObject().apply {
            put("schemaVersion", SCHEMA_VERSION)
            put("historyStartedAt", data.historyStartedAt)
            put("elements", array(data.elements.map(::elementJson)))
            put("readingStates", array(data.readingStates.map { r -> JSONObject().apply {
                put("elementId", r.elementId); put("availableAt", r.availableAt)
                put("completed", r.completed); put("scrollOffset", r.scrollOffset); put("progress", r.progress)
            } }))
            put("reviewEvents", array(data.reviewEvents.map { e -> JSONObject().apply {
                put("eventId", e.eventId); put("cardId", e.cardId); put("reviewedAt", e.reviewedAt)
                put("quality", e.quality); nullable("durationMs", e.durationMs); nullable("elapsedMs", e.elapsedMs)
                put("before", snapshotJson(e.before)); put("after", snapshotJson(e.after))
                put("algorithmId", e.algorithmId); put("algorithmVersion", e.algorithmVersion)
                put("cardContent", e.cardContent); put("cardAnswer", e.cardAnswer); put("cardTitle", e.cardTitle)
            } }))
            put("algorithmStates", array(data.algorithmStates.map { s -> JSONObject().apply {
                put("cardId", s.cardId); put("algorithmId", s.algorithmId); put("algorithmVersion", s.algorithmVersion)
                put("stateJson", s.stateJson); nullable("updatedAt", s.updatedAt)
            } }))
            put("predictions", array(data.predictions.map { p -> JSONObject().apply {
                put("predictionId", p.predictionId); put("cardId", p.cardId)
                put("algorithmId", p.algorithmId); put("algorithmVersion", p.algorithmVersion)
                put("predictedAt", p.predictedAt); nullable("reviewEventId", p.reviewEventId)
                nullable("recallProbability", p.recallProbability); nullable("intervalDays", p.intervalDays)
            } }))
        }.toString()
    }

    /** Digest covers the exact decoded UTF-8 payload, independent of outer JSON formatting. */
    fun backup(data: StoreData): String {
        val payload = encode(data)
        return JSONObject().apply {
            put("format", BACKUP_FORMAT); put("backupVersion", BACKUP_VERSION)
            put("sha256", sha256(payload)); put("payload", payload)
        }.toString()
    }

    /** Legacy/raw data has structural validation only; envelopes must pass their digest. */
    fun decodeBackup(text: String, now: Long = System.currentTimeMillis()): StoreData {
        val root = parseRoot(text)
        if (root is JSONObject && (root.has("format") || root.has("payload") || root.has("sha256") || root.has("backupVersion"))) {
            require(root.string("format") == BACKUP_FORMAT) { "不支持的备份格式" }
            require(root.int("backupVersion") == BACKUP_VERSION) { "不支持的备份版本" }
            val payload = root.string("payload")
            val checksum = root.string("sha256")
            require(checksum.matches(Regex("[0-9a-f]{64}")) && checksum == sha256(payload)) { "备份 SHA-256 校验失败" }
            return decode(payload, now)
        }
        return decode(text, now)
    }

    fun validate(data: StoreData) {
        require(data.historyStartedAt >= 0) { "历史记录起点无效" }
        val ids = data.elements.map { it.id }
        require(ids.size == ids.toSet().size) { "知识条目 ID 重复" }
        val byId = data.elements.associateBy { it.id }
        for (e in data.elements) {
            require(e.id > 0 && e.type in setOf("FOLDER", "TOPIC", "ITEM")) { "知识条目 ID 或类型无效" }
            require(e.priority in 0..100) { "优先级超出范围" }
            validateSnapshot(e.scheduleSnapshot())
            timestamp(e.createdAt); timestamp(e.updatedAt)
            require(e.parentId == null || byId.containsKey(e.parentId)) { "存在无效的上级引用" }
            require(e.parentId != e.id) { "条目不能引用自身为上级" }
        }
        // Iterative walk avoids recursion limits for deeply nested, imported libraries.
        val verified = mutableSetOf<Long>()
        for (e in data.elements) {
            val path = mutableSetOf<Long>()
            var id: Long? = e.id
            while (id != null && id !in verified) {
                require(path.add(id)) { "上级引用存在循环" }
                id = byId[id]?.parentId
            }
            verified.addAll(path)
        }
        require(data.readingStates.map { it.elementId }.distinct().size == data.readingStates.size) { "阅读状态重复" }
        require(data.readingStates.map { it.elementId }.toSet() == data.elements.filter { it.type == "TOPIC" }.map { it.id }.toSet()) { "阅读状态必须与文章及摘录一一对应" }
        data.readingStates.forEach { r ->
            require(r.availableAt >= 0 && r.scrollOffset >= 0 && r.progress.isFinite() && r.progress in 0.0..1.0) { "阅读位置或时间无效" }
        }
        require(data.reviewEvents.map { it.eventId }.distinct().size == data.reviewEvents.size) { "复习事件 ID 重复" }
        val eventsById = data.reviewEvents.associateBy { it.eventId }
        data.reviewEvents.forEach { e ->
            require(e.eventId.isNotBlank() && e.cardId > 0 && e.reviewedAt >= 0 && e.quality in 0..5) { "复习事件字段无效" }
            require(byId[e.cardId] == null || byId[e.cardId]?.type == "ITEM") { "复习历史 ID 与现有条目类型冲突" }
            require(e.algorithmId.isNotBlank() && e.algorithmVersion.isNotBlank()) { "复习事件缺少算法版本" }
            timestamp(e.durationMs); timestamp(e.elapsedMs)
            validateSnapshot(e.before); validateSnapshot(e.after)
            require(e.after.lastReviewAt == e.reviewedAt) { "复习事件时间与结果快照不一致" }
            val actualElapsed = e.before.lastReviewAt?.takeIf { it <= e.reviewedAt }?.let { e.reviewedAt - it }
            require(e.elapsedMs == actualElapsed) { "复习事件实际间隔与已知历史不一致" }
        }
        require(data.algorithmStates.map { Triple(it.cardId, it.algorithmId, it.algorithmVersion) }.distinct().size == data.algorithmStates.size) { "算法状态重复" }
        data.algorithmStates.forEach { s ->
            require(s.cardId > 0 && s.algorithmId.isNotBlank() && s.algorithmVersion.isNotBlank()) { "算法状态标识无效" }
            require(byId[s.cardId]?.type == "ITEM") { "算法状态引用了不存在的卡片" }
            timestamp(s.updatedAt)
            require(parseRoot(s.stateJson) is JSONObject) { "算法状态必须是 JSON 对象" }
        }
        require(data.predictions.map { it.predictionId }.distinct().size == data.predictions.size) { "算法预测 ID 重复" }
        data.predictions.forEach { p ->
            require(p.predictionId.isNotBlank() && p.cardId > 0 && p.algorithmId.isNotBlank() && p.algorithmVersion.isNotBlank() && p.predictedAt >= 0) { "算法预测标识无效" }
            require(p.recallProbability == null || (p.recallProbability.isFinite() && p.recallProbability in 0.0..1.0)) { "回忆概率无效" }
            require(p.intervalDays == null || (p.intervalDays.isFinite() && p.intervalDays >= 0)) { "预测间隔无效" }
            p.reviewEventId?.let { eventId ->
                require(eventsById[eventId]?.cardId == p.cardId) { "算法预测引用了不匹配的复习事件" }
            }
        }
    }

    private fun migrateLegacy(array: JSONArray, now: Long): StoreData {
        val elements = (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            SmElement(
                id = o.long("id"), type = o.string("type"), content = o.string("content"),
                answer = o.optionalString("answer", ""), priority = o.optionalInt("priority", 50),
                repetitions = o.optionalInt("repetitions", 0), intervalDays = o.optionalInt("intervalDays", 0),
                easeFactor = o.optionalDouble("easeFactor", 2.5), nextReviewTime = o.optionalLong("nextReviewTime", now),
                parentId = o.nullableLong("parentId", allowMissing = true)
            )
        }
        return StoreData(elements = elements,
            readingStates = elements.filter { it.type == "TOPIC" }.map { ReadingState(it.id, it.nextReviewTime) },
            historyStartedAt = now)
    }

    private fun decodeStore(o: JSONObject): StoreData {
        require(o.int("schemaVersion") == SCHEMA_VERSION) { "不支持的数据版本，已停止读取和写入" }
        return StoreData(
            elements = objects(o, "elements").map { e -> SmElement(
                id = e.long("id"), type = e.string("type"), content = e.string("content"),
                answer = e.string("answer"), priority = e.int("priority"), repetitions = e.int("repetitions"),
                intervalDays = e.int("intervalDays"), easeFactor = e.double("easeFactor"), nextReviewTime = e.long("nextReviewTime"),
                parentId = e.nullableLong("parentId"), title = e.string("title"), createdAt = e.nullableLong("createdAt"),
                updatedAt = e.nullableLong("updatedAt"), lastReviewAt = e.nullableLong("lastReviewAt")
            ) },
            readingStates = objects(o, "readingStates").map { r -> ReadingState(
                r.long("elementId"), r.long("availableAt"), r.boolean("completed"), r.int("scrollOffset"), r.double("progress")
            ) },
            reviewEvents = objects(o, "reviewEvents").map { e -> ReviewEvent(
                eventId = e.string("eventId"), cardId = e.long("cardId"), reviewedAt = e.long("reviewedAt"), quality = e.int("quality"),
                durationMs = e.nullableLong("durationMs"), elapsedMs = e.nullableLong("elapsedMs"),
                before = snapshot(e.getJSONObject("before")), after = snapshot(e.getJSONObject("after")),
                algorithmId = e.string("algorithmId"), algorithmVersion = e.string("algorithmVersion"),
                cardContent = e.string("cardContent"), cardAnswer = e.string("cardAnswer"), cardTitle = e.string("cardTitle")
            ) },
            algorithmStates = objects(o, "algorithmStates").map { s -> AlgorithmState(
                s.long("cardId"), s.string("algorithmId"), s.string("algorithmVersion"), s.string("stateJson"), s.nullableLong("updatedAt")
            ) },
            predictions = objects(o, "predictions").map { p -> AlgorithmPrediction(
                p.string("predictionId"), p.long("cardId"), p.string("algorithmId"), p.string("algorithmVersion"),
                p.long("predictedAt"), p.nullableString("reviewEventId"), p.nullableDouble("recallProbability"), p.nullableDouble("intervalDays")
            ) },
            historyStartedAt = o.long("historyStartedAt")
        )
    }

    private fun elementJson(e: SmElement) = JSONObject().apply {
        put("id", e.id); put("type", e.type); put("content", e.content); put("answer", e.answer)
        put("priority", e.priority); put("repetitions", e.repetitions); put("intervalDays", e.intervalDays)
        put("easeFactor", e.easeFactor); put("nextReviewTime", e.nextReviewTime); nullable("parentId", e.parentId)
        put("title", e.title); nullable("createdAt", e.createdAt); nullable("updatedAt", e.updatedAt); nullable("lastReviewAt", e.lastReviewAt)
    }

    private fun snapshotJson(s: ScheduleSnapshot) = JSONObject().apply {
        put("repetitions", s.repetitions); put("intervalDays", s.intervalDays); put("easeFactor", s.easeFactor)
        put("nextReviewTime", s.nextReviewTime); nullable("lastReviewAt", s.lastReviewAt)
    }

    private fun snapshot(o: JSONObject) = ScheduleSnapshot(o.int("repetitions"), o.int("intervalDays"), o.double("easeFactor"), o.long("nextReviewTime"), o.nullableLong("lastReviewAt"))
    private fun validateSnapshot(s: ScheduleSnapshot) {
        require(s.repetitions >= 0 && s.intervalDays >= 0 && s.easeFactor.isFinite() && s.easeFactor > 0 && s.nextReviewTime >= 0) { "调度状态数值无效" }
        timestamp(s.lastReviewAt)
    }
    private fun timestamp(value: Long?) { require(value == null || value >= 0) { "时间或时长不得为负数" } }
    private fun array(values: List<JSONObject>) = JSONArray().apply { values.forEach { put(it) } }
    private fun objects(o: JSONObject, name: String): List<JSONObject> {
        val a = o.getJSONArray(name)
        return (0 until a.length()).map { a.getJSONObject(it) }
    }
    private fun JSONObject.nullable(key: String, value: Any?) { put(key, value ?: JSONObject.NULL) }
    private fun JSONObject.string(key: String): String = get(key).let { require(it is String) { "$key 必须是文本" }; it }
    private fun JSONObject.boolean(key: String): Boolean = get(key).let { require(it is Boolean) { "$key 必须是布尔值" }; it }
    private fun JSONObject.long(key: String): Long = get(key).let {
        require(it is Int || it is Long) { "$key 必须是整数" }; (it as Number).toLong()
    }
    private fun JSONObject.int(key: String): Int = long(key).let { require(it in Int.MIN_VALUE..Int.MAX_VALUE) { "$key 超出整数范围" }; it.toInt() }
    private fun JSONObject.double(key: String): Double = get(key).let {
        require(it is Number) { "$key 必须是数值" }; it.toDouble().also { d -> require(d.isFinite()) { "$key 数值无效" } }
    }
    private fun JSONObject.nullableLong(key: String, allowMissing: Boolean = false): Long? {
        require(allowMissing || has(key)) { "缺少字段 $key" }
        return if (!has(key) || get(key) === JSONObject.NULL) null else long(key)
    }
    private fun JSONObject.nullableString(key: String): String? { require(has(key)) { "缺少字段 $key" }; return if (get(key) === JSONObject.NULL) null else string(key) }
    private fun JSONObject.nullableDouble(key: String): Double? { require(has(key)) { "缺少字段 $key" }; return if (get(key) === JSONObject.NULL) null else double(key) }
    private fun JSONObject.optionalString(key: String, fallback: String) = if (has(key)) string(key) else fallback
    private fun JSONObject.optionalInt(key: String, fallback: Int) = if (has(key)) int(key) else fallback
    private fun JSONObject.optionalLong(key: String, fallback: Long) = if (has(key)) long(key) else fallback
    private fun JSONObject.optionalDouble(key: String, fallback: Double) = if (has(key)) double(key) else fallback
    private fun sha256(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun parseRoot(text: String): Any {
        require(text.isNotBlank()) { "JSON 文件为空" }
        // Android's JSONTokener is intentionally permissive (duplicate keys, comments,
        // unquoted names). Reject these before decoding to avoid silent data replacement.
        val normalized = text.removePrefix("\uFEFF")
        JsonSyntax(normalized).check()
        val tokener = JSONTokener(normalized)
        val root = tokener.nextValue()
        require(tokener.nextClean() == '\u0000') { "JSON 文件末尾包含额外内容" }
        return root
    }

    private class JsonSyntax(private val text: String) {
        private var position = 0
        fun check() {
            value(0)
            space()
            require(position == text.length) { "JSON 文件末尾包含额外内容" }
        }
        private fun space() { while (position < text.length && text[position] in " \t\r\n") position++ }
        private fun take(char: Char): Boolean {
            space()
            if (position < text.length && text[position] == char) { position++; return true }
            return false
        }
        private fun expect(char: Char) { require(take(char)) { "JSON 结构无效（位置 $position）" } }
        private fun value(depth: Int) {
            require(depth <= 64) { "JSON 嵌套过深" }
            space()
            require(position < text.length) { "JSON 内容不完整" }
            when (text[position]) {
                '{' -> {
                    position++
                    val names = mutableSetOf<String>()
                    if (!take('}')) {
                        do {
                            space()
                            val name = string()
                            require(names.add(name)) { "JSON 字段重复：$name" }
                            expect(':'); value(depth + 1)
                        } while (take(','))
                        expect('}')
                    }
                }
                '[' -> {
                    position++
                    if (!take(']')) {
                        do { value(depth + 1) } while (take(','))
                        expect(']')
                    }
                }
                '"' -> string()
                't' -> literal("true")
                'f' -> literal("false")
                'n' -> literal("null")
                '-', in '0'..'9' -> number()
                else -> throw IllegalArgumentException("JSON 值无效（位置 $position）")
            }
        }
        private fun literal(word: String) {
            require(text.startsWith(word, position)) { "JSON 值无效（位置 $position）" }
            position += word.length
        }
        private fun string(): String {
            require(position < text.length && text[position++] == '"') { "JSON 字段必须使用双引号" }
            val decoded = StringBuilder()
            while (position < text.length) {
                val char = text[position++]
                if (char == '"') return decoded.toString()
                require(char.code >= 32) { "JSON 文本包含未转义控制字符" }
                if (char != '\\') decoded.append(char) else {
                    require(position < text.length) { "JSON 转义不完整" }
                    when (val escape = text[position++]) {
                        '"', '\\', '/' -> decoded.append(escape)
                        'b' -> decoded.append('\b')
                        'f' -> decoded.append('\u000C')
                        'n' -> decoded.append('\n')
                        'r' -> decoded.append('\r')
                        't' -> decoded.append('\t')
                        'u' -> {
                            require(position + 4 <= text.length) { "JSON Unicode 转义不完整" }
                            val code = text.substring(position, position + 4).toIntOrNull(16)
                            require(code != null && text.substring(position, position + 4).all { it in "0123456789abcdefABCDEF" }) { "JSON Unicode 转义无效" }
                            decoded.append(code.toChar()); position += 4
                        }
                        else -> throw IllegalArgumentException("JSON 转义无效")
                    }
                }
            }
            throw IllegalArgumentException("JSON 文本未闭合")
        }
        private fun number() {
            val start = position
            if (text[position] == '-') position++
            require(position < text.length && text[position] in '0'..'9') { "JSON 数字无效" }
            if (text[position] == '0') position++ else digits()
            if (position < text.length && text[position] == '.') { position++; digits() }
            if (position < text.length && text[position] in "eE") {
                position++
                if (position < text.length && text[position] in "+-") position++
                digits()
            }
            require(text.substring(start, position).toDoubleOrNull()?.isFinite() == true) { "JSON 数字超出支持范围" }
        }
        private fun digits() {
            val start = position
            while (position < text.length && text[position] in '0'..'9') position++
            require(position > start) { "JSON 数字不完整" }
        }
    }
}

/**
 * One snapshot contains both the schedule and its immutable review events.
 * All operations are serialized, and a caller must publish UI state only after save returns.
 * A failed initial read never authorizes a subsequent save of an empty collection.
 */
class SuperMemoRepository internal constructor(
    private val directory: File,
    private val beforeCommit: (() -> Unit)?
) {
    constructor(directory: File) : this(directory, null)

    private val atomicFile = AtomicFile(File(directory, "supermemo_elements.json"))
    private val backupDirectory = File(directory, "safety-backups")
    private var readyForSave = false

    @Synchronized
    fun load(): StoreData {
        readyForSave = false
        val raw = readCurrentOrNull()
        if (raw == null) {
            if (File(atomicFile.baseFile.path + ".new").exists()) {
                throw IOException("发现未完成的首次保存。已停止写入，请从备份恢复。")
            }
            readyForSave = true
            return StoreData()
        }
        val text = decodeUtf8(raw)
        val loaded = StoreCodec.decode(text)
        StoreCodec.validate(loaded)
        if (text.trimStart().startsWith("[")) {
            // Preserve the exact 2.0/2.1 bytes before changing the on-disk schema.
            writeSafetyBackup(raw, "before-migration")
            writeAtomically(encoded(loaded), raw)
        }
        readyForSave = true
        return loaded
    }

    @Synchronized
    fun save(data: StoreData) {
        check(readyForSave) { "数据尚未成功读取，已禁止覆盖保存。请先恢复备份。" }
        val next = encoded(data)
        val previous = readCurrentOrNull()
        writeAtomically(next, previous)
    }

    @Synchronized
    fun exportBackup(): String {
        val text = StoreCodec.backup(load())
        requireSize(text.toByteArray(Charsets.UTF_8))
        return text
    }

    /** Validation and the rescue copy both complete before the active snapshot is replaced. */
    @Synchronized
    fun restore(data: StoreData): StoreData {
        val next = encoded(data)
        // An interrupted first write has no base file; retain that artifact as well.
        val unfinished = File(atomicFile.baseFile.path + ".new")
        if (unfinished.isFile) {
            writeSafetyBackup(unfinished.inputStream().use(::readBounded), "unfinished-write")
        }
        val previous = readCurrentOrNull()
        if (previous != null) writeSafetyBackup(previous, "before-restore")
        writeAtomically(next, previous)
        readyForSave = true
        return data
    }

    /** Safety copies are never pruned automatically. They are also lost on uninstall. */
    @Synchronized
    fun safetyBackups(): List<File> = backupDirectory.listFiles()
        ?.filter { it.isFile && it.name.endsWith(".json") }
        ?.sortedByDescending { it.name }
        ?: emptyList()

    @Synchronized
    fun readSafetyBackup(file: File): StoreData {
        require(file.canonicalFile.parentFile == backupDirectory.canonicalFile && file.name.endsWith(".json")) {
            "只能读取本应用的安全备份。"
        }
        val raw = file.inputStream().use(::readBounded)
        val checksumFile = File(file.path + ".sha256")
        require(checksumFile.isFile && checksumFile.length() <= 128L) { "安全备份缺少有效校验文件。" }
        val expected = checksumFile.readText(Charsets.US_ASCII).trim()
        require(expected.matches(Regex("[0-9a-f]{64}")) && sha256(raw) == expected) {
            "安全备份校验失败，未修改当前数据。"
        }
        return StoreCodec.decodeBackup(decodeUtf8(raw))
    }

    private fun encoded(data: StoreData): ByteArray {
        StoreCodec.validate(data)
        return StoreCodec.encode(data).toByteArray(Charsets.UTF_8).also(::requireSize)
    }

    private fun readCurrentOrNull(): ByteArray? {
        if (!atomicFile.baseFile.exists() && !File(atomicFile.baseFile.path + ".bak").exists()) return null
        // openRead implements Android's recovery of an interrupted AtomicFile transaction.
        return atomicFile.openRead().use(::readBounded)
    }

    private fun writeAtomically(bytes: ByteArray, previous: ByteArray?) {
        var stream: FileOutputStream? = null
        try {
            stream = atomicFile.startWrite()
            stream.write(bytes)
            stream.flush()
            // AtomicFile.finishWrite logs some sync/rename errors instead of throwing.
            // Explicit sync plus read-back verification makes those failures visible.
            stream.fd.sync()
            beforeCommit?.invoke()
            atomicFile.finishWrite(stream)
            stream = null
            if (!sameBytes(readCurrentOrNull(), bytes)) throw IOException("保存后的文件校验失败。")
        } catch (failure: Exception) {
            val pending = stream
            if (pending != null) {
                try { atomicFile.failWrite(pending) } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
            }
            try {
                if (!sameBytes(readCurrentOrNull(), previous)) restorePrevious(previous)
            } catch (rollback: Exception) {
                // Do not allow another UI mutation after an unverified rollback.
                readyForSave = false
                failure.addSuppressed(rollback)
                throw IOException("保存失败且无法确认回滚，请保留文件并从安全备份恢复。", failure)
            }
            throw IOException("保存失败，原数据未被替换。${failure.message.orEmpty()}", failure)
        }
    }

    /** No injected checkpoint here: rollback must remain possible after the failed operation. */
    private fun restorePrevious(previous: ByteArray?) {
        if (previous == null) {
            atomicFile.delete()
            check(readCurrentOrNull() == null) { "无法删除未提交文件。" }
            return
        }
        val stream = atomicFile.startWrite()
        try {
            stream.write(previous)
            stream.flush()
            stream.fd.sync()
            atomicFile.finishWrite(stream)
        } catch (failure: Exception) {
            atomicFile.failWrite(stream)
            throw failure
        }
        check(sameBytes(readCurrentOrNull(), previous)) { "回滚后的文件校验失败。" }
    }

    private fun writeSafetyBackup(raw: ByteArray, reason: String): File {
        requireSize(raw)
        if (!backupDirectory.isDirectory && !backupDirectory.mkdirs()) {
            throw IOException("无法创建安全备份目录，已取消操作。")
        }
        val name = "${System.currentTimeMillis()}-$reason-${UUID.randomUUID()}.json"
        val target = File(backupDirectory, name)
        val temporary = File(backupDirectory, "$name.pending")
        val checksum = File(backupDirectory, "$name.sha256")
        val temporaryChecksum = File(backupDirectory, "$name.sha256.pending")
        // createNewFile prevents even an extremely unlikely UUID collision from overwriting a backup.
        check(temporary.createNewFile()) { "安全备份文件名冲突。" }
        try {
            writeAndSync(temporary, raw)
            check(temporaryChecksum.createNewFile()) { "校验文件名冲突。" }
            writeAndSync(temporaryChecksum, sha256(raw).toByteArray(Charsets.US_ASCII))
            check(!target.exists() && temporary.renameTo(target)) { "无法完成安全备份。" }
            check(!checksum.exists() && temporaryChecksum.renameTo(checksum)) { "无法完成安全备份校验。" }
            val actual = target.inputStream().use(::readBounded)
            check(sameBytes(actual, raw) && checksum.readText(Charsets.US_ASCII) == sha256(actual)) {
                "安全备份写入校验失败，已取消操作。"
            }
            return target
        } finally {
            // Only our own unique temporary files are removed; completed copies remain intact.
            temporary.delete()
            temporaryChecksum.delete()
        }
    }

    private fun writeAndSync(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { stream ->
            stream.write(bytes)
            stream.flush()
            stream.fd.sync()
        }
    }

    companion object {
        const val MAX_BACKUP_BYTES: Int = 32 * 1024 * 1024

        /** Consumes but does not close the caller-owned stream. Invalid UTF-8 is rejected. */
        @JvmStatic
        fun readUtf8(input: InputStream): String = decodeUtf8(readBounded(input))

        private fun readBounded(input: InputStream): ByteArray {
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                if (result.size().toLong() + count > MAX_BACKUP_BYTES) {
                    throw IOException("文件超过 32 MiB 限制，已停止读取。")
                }
                result.write(buffer, 0, count)
            }
            return result.toByteArray()
        }

        private fun decodeUtf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")

        private fun requireSize(bytes: ByteArray) {
            require(bytes.size <= MAX_BACKUP_BYTES) { "数据超过 32 MiB 文件限制。" }
        }

        private fun sameBytes(left: ByteArray?, right: ByteArray?): Boolean =
            if (left == null || right == null) left == null && right == null else left.contentEquals(right)

        private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
// END OF MainActivity.kt - SuperMemo 2.2
