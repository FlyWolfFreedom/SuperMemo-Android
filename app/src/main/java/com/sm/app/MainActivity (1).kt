package com.sm.app

import android.os.Bundle
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.input.TextFieldValue
import androidx.activity.compose.BackHandler
import android.content.Intent
import android.util.AtomicFile
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

data class SmElement(val id: Long, val type: String, val content: String,
    val answer: String = "", val priority: Int = 50, val repetitions: Int = 0,
    val intervalDays: Int = 0, val easeFactor: Double = 2.5,
    val nextReviewTime: Long = System.currentTimeMillis(), val parentId: Long? = null)

class MainActivity : ComponentActivity() {
    private var sharedText by mutableStateOf("")
    private fun receive(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND && i.type == "text/plain")
            sharedText = i.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        receive(intent)
        val file = AtomicFile(File(filesDir, "supermemo_elements.json"))
        val loaded = runCatching { load(file) }
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) {
            if (loaded.isFailure) Text("学习数据读取失败。为保护原数据，已停止写入。请先备份并修复数据文件。")
            else SuperMemoApp(loaded.getOrThrow(), sharedText, { sharedText = "" }) { save(file, it) }
        } } }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); receive(intent) }
}

private fun load(file: AtomicFile): List<SmElement> {
    if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return emptyList()
    val a = JSONArray(String(file.readFully(), Charsets.UTF_8))
    return (0 until a.length()).map { i -> val o = a.getJSONObject(i)
        SmElement(o.getLong("id"), o.getString("type"), o.getString("content"),
            o.optString("answer"), o.optInt("priority",50), o.optInt("repetitions"),
            o.optInt("intervalDays"), o.optDouble("easeFactor",2.5),
            o.optLong("nextReviewTime",System.currentTimeMillis()),
            if(o.isNull("parentId")) null else o.getLong("parentId")) }
}
private fun save(file: AtomicFile, list: List<SmElement>) {
    val a = JSONArray()
    list.forEach { e -> a.put(JSONObject().apply {
        put("id",e.id); put("type",e.type); put("content",e.content); put("answer",e.answer)
        put("priority",e.priority); put("repetitions",e.repetitions); put("intervalDays",e.intervalDays)
        put("easeFactor",e.easeFactor); put("nextReviewTime",e.nextReviewTime); put("parentId",e.parentId ?: JSONObject.NULL)
    }) }
    val stream = file.startWrite()
    try { stream.write(a.toString().toByteArray(Charsets.UTF_8)); file.finishWrite(stream) }
    catch (e: Exception) { file.failWrite(stream); throw e }
}
private fun review(e: SmElement, q: Int): SmElement {
    val interval = if(q < 3) 0 else when(e.repetitions) { 0 -> 1; 1 -> 6; else -> max(1,(e.intervalDays*e.easeFactor).roundToInt()) }
    val ef = max(1.3,e.easeFactor + 0.1 - (5-q)*(0.08+(5-q)*0.02))
    return e.copy(repetitions=if(q<3) 0 else e.repetitions+1, intervalDays=interval,
        easeFactor=ef, nextReviewTime=System.currentTimeMillis()+if(q<3) 600000L else interval*86400000L)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SuperMemoApp(initial: List<SmElement>, incoming: String, consumed: () -> Unit, persist: (List<SmElement>) -> Unit) {
    var data by remember { mutableStateOf(initial) }
    var tab by remember { mutableStateOf(0) }
    var folder by remember { mutableStateOf<Long?>(null) }
    var opened by remember { mutableStateOf<Long?>(null) }
    var draft by remember { mutableStateOf<SmElement?>(null) }
    var deleting by remember { mutableStateOf<SmElement?>(null) }
    var error by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var completed by remember { mutableStateOf(0) }
    var postpone by remember { mutableStateOf(false) }
    var fontSize by remember { mutableStateOf(18) }
    var notice by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    fun commit(next: List<SmElement>): Boolean = try { persist(next); data = next; true } catch(e: Exception) { error = "保存失败：${e.message}"; false }
    fun id() = max(System.currentTimeMillis(), (data.maxOfOrNull { it.id } ?: 0L) + 1)
    fun update(e: SmElement) = commit(data.map { if(it.id == e.id) e else it })
    fun create(type: String, parent: Long? = folder, content: String = "", answer: String = "") {
        draft = SmElement(id(), type, content, answer, parentId = parent)
    }
    LaunchedEffect(incoming) { if(incoming.isNotBlank()) { create("TOPIC", null, incoming); consumed() } }
    LaunchedEffect(Unit) { while(true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1000L) } }
    val due = data.filter { it.type == "ITEM" && it.nextReviewTime <= now }.sortedByDescending { it.priority }
    val reading = data.filter { it.type == "TOPIC" && it.nextReviewTime <= now }.sortedByDescending { it.priority }
    val current = data.firstOrNull { it.id == opened }
    BackHandler(current != null || folder != null) {
        if(current != null) opened = null else folder = data.firstOrNull { it.id == folder }?.parentId
    }
    Scaffold(
        topBar = { TopAppBar(title = { Text(if(current != null) (if(current.type == "ITEM") "记忆复习" else "全屏阅读") else listOf("今日学习","知识库","渐进阅读","记忆复习","我的")[tab]) }, navigationIcon = {
            if(current != null || (tab == 1 && folder != null)) TextButton(onClick = { if(current != null) opened = null else folder = data.firstOrNull { it.id == folder }?.parentId }) { Text("返回") }
        }) },
        bottomBar = { if(current == null) NavigationBar {
            listOf("今日","知识库","阅读","复习","我的").forEachIndexed { i, label ->
                NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Text(listOf("◷","▤","▧","✓","○")[i]) }, label = { Text(label) })
            }
        } }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if(current != null) {
                key(current.id) {
                    var selection by remember(current.content) { mutableStateOf(TextFieldValue(current.content)) }
                    var reveal by remember { mutableStateOf(false) }
                    Text("优先级 ${current.priority}", style = MaterialTheme.typography.labelMedium)
                    val source = data.firstOrNull { it.id == current.parentId && it.type != "FOLDER" }
                    if(source != null) TextButton(onClick = { opened = source.id }) { Text("查看原文 ›") }
                    else Text("原始资料 · 无上级原文", style = MaterialTheme.typography.labelSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { draft = current }) { Text("编辑") }
                        TextButton(onClick = {
                            val full = current.content + (if(current.answer.isNotBlank()) "\n答案：${current.answer}" else "") + (source?.let { "\n原文：${it.content}" } ?: "")
                            clipboard.setText(AnnotatedString(full)); notice = "已复制，可粘贴到AI"
                        }) { Text("复制给AI") }
                        TextButton(onClick = { deleting = current }) { Text("删除") }
                    }
                    if(notice.isNotBlank()) Text(notice, style = MaterialTheme.typography.labelSmall)
                    if(current.type == "ITEM") {
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            SelectionContainer { Text(current.content, style = MaterialTheme.typography.headlineSmall) }
                            if(reveal) { HorizontalDivider(); SelectionContainer { Text(current.answer, style = MaterialTheme.typography.titleLarge) } }
                        }
                        if(!reveal) Button(onClick = { reveal = true }, modifier = Modifier.fillMaxWidth()) { Text("显示答案") }
                        else {
                            Text("选择记忆程度 · 按钮显示下次复习间隔")
                            ScoreButtons(current) { q -> if(update(review(current,q))) { completed++; opened = due.firstOrNull { it.id != current.id }?.id; tab = 3; notice = if(opened == null) "本轮复习完成" else "" } }
                        }
                    } else {
                        Row { Text("长按正文选中文字", modifier = Modifier.weight(1f)); TextButton(onClick = { fontSize = if(fontSize == 18) 22 else 18 }) { Text("字号 Aa") } }
                        OutlinedTextField(value = selection, onValueChange = { selection = it.copy(text = current.content) }, readOnly = true, modifier = Modifier.weight(1f).fillMaxWidth(), textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = fontSize.sp))
                        val range = selection.selection
                        val chosen = current.content.substring(range.min.coerceIn(0,current.content.length), range.max.coerceIn(0,current.content.length))
                        Text(if(chosen.isBlank()) "尚未选中文字：长按正文并拖动选区" else "已选 ${chosen.length} 字", style = MaterialTheme.typography.labelSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = chosen.isNotBlank(), onClick = { create("TOPIC",current.id,chosen) }, modifier = Modifier.weight(1f)) { Text("生成摘录") }
                            Button(enabled = chosen.isNotBlank(), onClick = {
                                val start = max(0,range.min-100); val end = minOf(current.content.length,range.max+100)
                                create("ITEM",current.id,current.content.substring(start,range.min)+"[…]"+current.content.substring(range.max,end),chosen)
                            }, modifier = Modifier.weight(1f)) { Text("挖空制卡") }
                        }
                        OutlinedButton(onClick = { postpone = true }, modifier = Modifier.fillMaxWidth()) { Text("延后阅读") }
                        if(postpone) AlertDialog(onDismissRequest = { postpone = false }, title = { Text("下次阅读时间") }, text = { Column { listOf(1,3,7,30).forEach { days -> TextButton(onClick = { if(update(current.copy(nextReviewTime = System.currentTimeMillis() + days * 86400000L))) { postpone = false; opened = reading.firstOrNull { it.id != current.id }?.id; tab = 2 } }) { Text("${days}天后") } } } }, confirmButton = { TextButton(onClick = { postpone = false }) { Text("取消") } })
                    }
                }
            } else when(tab) {
                0 -> {
                    Text("学习概览", style = MaterialTheme.typography.headlineSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("待复习" to due.size,"待读" to reading.size,"本次完成" to completed).forEach { (label,n) -> Card(Modifier.weight(1f)) { Column(Modifier.padding(12.dp)) { Text(n.toString(),style = MaterialTheme.typography.headlineMedium); Text(label) } } }
                    }
                    Button(onClick = { tab = 3; opened = due.firstOrNull()?.id }, modifier = Modifier.fillMaxWidth()) { Text("开始复习") }
                    OutlinedButton(onClick = { tab = 2; opened = reading.firstOrNull()?.id }, modifier = Modifier.fillMaxWidth()) { Text("继续阅读") }
                    Text("快捷录入", style = MaterialTheme.typography.titleMedium)
                    Button(onClick = { create("TOPIC",null) }, modifier = Modifier.fillMaxWidth()) { Text("＋ 导入文章") }
                    OutlinedButton(onClick = { create("ITEM",null) }, modifier = Modifier.fillMaxWidth()) { Text("＋ 创建问答卡片") }
                }
                1 -> {
                    Text(data.firstOrNull { it.id == folder }?.content ?: "全部知识", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(search,{search=it},label={Text("全局搜索")},singleLine=true,modifier=Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick={create("FOLDER")}){Text("＋ 文件夹")}
                        TextButton(onClick={create("TOPIC")}){Text("＋ 文章")}
                        TextButton(onClick={create("ITEM")}){Text("＋ 卡片")}
                    }
                    val entries = data.filter { if(search.isBlank()) it.parentId == folder else it.content.contains(search,true)||it.answer.contains(search,true) }.sortedBy { it.type != "FOLDER" }
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        items(entries,key={it.id}) { e -> EntryRow(e,{ if(e.type=="FOLDER") {folder=e.id;search=""} else opened=e.id },{draft=e},{deleting=e}) }
                    }
                }
                2,3 -> {
                    val entries = if(tab==2) reading else due
                    Text("当前到期 ${entries.size} 项")
                    if(notice.isNotBlank()) Text(notice)
                    if(entries.isEmpty()) Text("当前没有到期内容，可在知识库中查看全部资料。")
                    else Button(onClick={opened=entries.first().id},modifier=Modifier.fillMaxWidth()){Text("开始学习")}
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) { items(entries,key={it.id}) { e -> EntryRow(e,{opened=e.id},{draft=e},{deleting=e}) } }
                }
                else -> {
                    Text("本地知识统计",style=MaterialTheme.typography.titleLarge)
                    Text("文章及摘录：${data.count{it.type=="TOPIC"}}")
                    Text("记忆卡片：${data.count{it.type=="ITEM"}}")
                    Text("文件夹：${data.count{it.type=="FOLDER"}}")
                    Text("算法：SM-2 · 忘记后10分钟重学")
                    Text("数据保存在设备本地。当前版本尚未提供备份恢复。")
                }
            }
        }
    }
    draft?.let { e ->
        key(e.id) {
            var content by remember { mutableStateOf(e.content) }
            var answer by remember { mutableStateOf(e.answer) }
            var priority by remember { mutableStateOf(e.priority.toFloat()) }
            AlertDialog(onDismissRequest={draft=null},title={Text(when(e.type){"FOLDER"->"文件夹";"ITEM"->"问答卡片";else->"文章或摘录"})},text={
                Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(content,{content=it},label={Text(if(e.type=="ITEM") "问题" else if(e.type=="FOLDER") "名称" else "正文")},modifier=Modifier.fillMaxWidth(),maxLines=8)
                    if(e.type=="ITEM") OutlinedTextField(answer,{answer=it},label={Text("答案")},modifier=Modifier.fillMaxWidth(),maxLines=6)
                    if(e.type!="FOLDER") { Text("优先级 ${priority.roundToInt()}"); Slider(priority,{priority=it},valueRange=0f..100f) }
                }
            },confirmButton={Button(enabled=content.isNotBlank()&&(e.type!="ITEM"||answer.isNotBlank()),onClick={
                val edited=e.copy(content=content.trim(),answer=answer.trim(),priority=priority.roundToInt())
                if(commit(if(data.any{it.id==e.id}) data.map{if(it.id==e.id) edited else it} else data+edited)) draft=null
            }){Text("保存")}},dismissButton={TextButton(onClick={draft=null}){Text("取消")}})
        }
    }
    deleting?.let { e -> AlertDialog(onDismissRequest={deleting=null},title={Text("确认删除")},text={Text("仅删除当前条目，下级内容将移至其上级。")},confirmButton={Button(onClick={if(commit(data.filterNot{it.id==e.id}.map{if(it.parentId==e.id) it.copy(parentId=e.parentId) else it})) { if(opened==e.id) opened=null; if(folder==e.id) folder=e.parentId; deleting=null }}){Text("删除")}},dismissButton={TextButton(onClick={deleting=null}){Text("取消")}}) }
    if(error.isNotBlank()) AlertDialog(onDismissRequest={error=""},title={Text("错误")},text={Text(error)},confirmButton={TextButton(onClick={error=""}){Text("确定")}})
}

@Composable
private fun EntryRow(e: SmElement, open: () -> Unit, edit: () -> Unit, delete: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = open)) {
        Column(Modifier.padding(12.dp)) {
            Text(when(e.type){"FOLDER"->"文件夹";"ITEM"->"记忆卡片";else->"阅读资料"},style=MaterialTheme.typography.labelMedium)
            Text(e.content,maxLines=3,style=MaterialTheme.typography.bodyLarge)
            Row { TextButton(onClick=open){Text(if(e.type == "FOLDER") "进入" else if(e.type == "ITEM") "复习" else "全屏阅读")}; TextButton(onClick=edit){Text("编辑")}; TextButton(onClick=delete){Text("删除")} }
        }
    }
}

@Composable
private fun ScoreButtons(e: SmElement, score: (Int) -> Unit) {
    val labels=listOf("完全忘记","错误","困难","勉强正确","正确","轻松正确")
    for(row in 0..1) Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
        for(q in row*3..row*3+2) OutlinedButton(onClick={score(q)},modifier=Modifier.weight(1f),contentPadding=PaddingValues(4.dp)) {
            Column { Text(labels[q],style=MaterialTheme.typography.labelSmall); Text(if(q<3) "10分钟" else "${review(e,q).intervalDays}天",style=MaterialTheme.typography.labelSmall) }
        }
    }
}
// END OF MainActivity.kt — SuperMemo 2.1
