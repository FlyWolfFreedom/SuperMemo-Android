package com.sm.app

import android.os.Bundle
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
    var input by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    var all by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Long?>(null) }
    var error by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(incoming) { if(incoming.isNotBlank()) { input = listOf(input,incoming).filter { it.isNotBlank() }.joinToString("\n\n"); consumed() } }
    fun commit(next: List<SmElement>): Boolean = try { persist(next); data=next; true } catch(e: Exception) { error="保存失败：${e.message}"; false }
    fun nextId(): Long = max(System.currentTimeMillis(), (data.maxOfOrNull { it.id } ?: 0L)+1)
    fun update(e: SmElement) = commit(data.map { if(it.id==e.id) e else it })
    fun addCards(s: String, parent: Long? = null): Boolean {
        val matches=Regex("\\{\\{(.+?)\\}\\}").findAll(s).toList()
        val id=nextId()
        val cards=if(matches.isEmpty()) listOf(SmElement(id,"ITEM","重点记忆：[... ]",s.trim(),85,parentId=parent))
        else matches.mapIndexed { i,m -> SmElement(id+i,"ITEM",s.replaceRange(m.range,"[...] ").replace("{{","").replace("}}",""),m.groupValues[1],85,parentId=parent) }
        return commit(data+cards)
    }
    
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var editing by remember { mutableStateOf<SmElement?>(null) }
    var deleting by remember { mutableStateOf<SmElement?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(1000L)
        }
    }

    val visible = data.filter {
        (all || it.nextReviewTime <= now) &&
        (search.isBlank() ||
            it.content.contains(search, true) ||
            it.answer.contains(search, true))
    }.sortedWith(
        compareByDescending<SmElement> { it.priority }
            .thenBy { it.nextReviewTime }
    )

    val current = data.firstOrNull { it.id == selected }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("SuperMemo 渐进学习") },
                actions = {
                    TextButton(onClick = { all = !all }) {
                        Text(if (all) "今日到期" else "全部知识")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "待学习：${data.count { it.nextReviewTime <= now }}  全部：${data.size}"
            )

            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text("输入文章或使用 {{关键词}} 挖空") },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 4
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        if (input.isNotBlank()) {
                            if (commit(data + SmElement(
                                nextId(), "TOPIC", input.trim()
                            ))) input = ""
                        }
                    }
                ) {
                    Text("导入文章")
                }

                OutlinedButton(
                    onClick = {
                        if (input.isNotBlank() && addCards(input)) {
                            input = ""
                        }
                    }
                ) {
                    Text("挖空制卡")
                }
            }

            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                label = { Text("搜索知识库") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )

            if (error.isNotBlank()) {
                Text(error, color = MaterialTheme.colorScheme.error)
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(visible, key = { it.id }) { item ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                if (item.type == "ITEM") "记忆卡片"
                                else "阅读文章"
                            )

                            Text(
                                "优先级：${item.priority} · 复习次数：${item.repetitions}",
                                style = MaterialTheme.typography.bodySmall
                            )

                            Text(item.content, maxLines = 5)

                            Row {
                                TextButton(
                                    onClick = { selected = item.id }
                                ) {
                                    Text("学习")
                                }

                                TextButton(
                                    onClick = { editing = item }
                                ) {
                                    Text("编辑")
                                }

                                TextButton(
                                    onClick = {
                                        clipboard.setText(
                                            AnnotatedString(
                                                item.content + "\n" + item.answer
                                            )
                                        )
                                    }
                                ) {
                                    Text("复制")
                                }

                                TextButton(
                                    onClick = { deleting = item }
                                ) {
                                    Text("删除")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (current != null) {
        var showAnswer by remember(current.id) {
            mutableStateOf(false)
        }
        var extract by remember(current.id) {
            mutableStateOf("")
        }

        AlertDialog(
            onDismissRequest = { selected = null },
            title = {
                Text(
                    if (current.type == "ITEM") "记忆复习"
                    else "渐进阅读"
                )
            },
            text = {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 450.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        SelectionContainer {
                            Text(current.content)
                        }
                    }

                    if (current.type == "ITEM") {
                        item {
                            Button(onClick = { showAnswer = true }) {
                                Text("显示答案")
                            }
                        }

                        if (showAnswer) {
                            item {
                                SelectionContainer {
                                    Text("答案：${current.answer}")
                                }
                            }

                            items((0..5).toList()) { score ->
                                OutlinedButton(
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        if (update(review(current, score))) {
                                            selected = null
                                        }
                                    }
                                ) {
                                    Text(
                                        when (score) {
                                            0 -> "0 - 完全忘记"
                                            1 -> "1 - 不认识"
                                            2 -> "2 - 想不起来"
                                            3 -> "3 - 勉强记住"
                                            4 -> "4 - 基本记住"
                                            else -> "5 - 完全记住"
                                        }
                                    )
                                }
                            }
                        }
                    } else {
                        item {
                            OutlinedTextField(
                                value = extract,
                                onValueChange = { extract = it },
                                label = { Text("粘贴摘录或挖空内容") },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        item {
                            Button(
                                onClick = {
                                    if (extract.isNotBlank()) {
                                        val child = SmElement(
                                            nextId(),
                                            "TOPIC",
                                            extract.trim(),
                                            priority = current.priority,
                                            parentId = current.id
                                        )
                                        if (commit(data + child)) extract = ""
                                    }
                                }
                            ) {
                                Text("保存摘录")
                            }
                        }

                        item {
                            OutlinedButton(
                                onClick = {
                                    if (extract.isNotBlank() &&
                                        addCards(extract, current.id)
                                    ) extract = ""
                                }
                            ) {
                                Text("摘录制卡")
                            }
                        }

                        item {
                            Button(
                                onClick = {
                                    if (update(current.copy(
                                        nextReviewTime =
                                            System.currentTimeMillis() +
                                            86400000L
                                    ))) selected = null
                                }
                            ) {
                                Text("明天继续阅读")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selected = null }) {
                    Text("关闭")
                }
            }
        )
    }

    editing?.let { original ->
        var content by remember(original.id) {
            mutableStateOf(original.content)
        }
        var answer by remember(original.id) {
            mutableStateOf(original.answer)
        }
        var priority by remember(original.id) {
            mutableStateOf(original.priority.toFloat())
        }

        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("编辑知识") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = content,
                        onValueChange = { content = it },
                        label = { Text("内容") },
                        maxLines = 5
                    )

                    if (original.type == "ITEM") {
                        OutlinedTextField(
                            value = answer,
                            onValueChange = { answer = it },
                            label = { Text("答案") },
                            maxLines = 4
                        )
                    }

                    Text("优先级：${priority.roundToInt()}")

                    Slider(
                        value = priority,
                        onValueChange = { priority = it },
                        valueRange = 0f..100f
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (content.isNotBlank() &&
                            update(original.copy(
                                content = content,
                                answer = answer,
                                priority = priority.roundToInt()
                            ))
                        ) editing = null
                    }
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { editing = null }) {
                    Text("取消")
                }
            }
        )
    }

    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("确认删除") },
            text = { Text("确定删除这条知识吗？其关联摘录将保留。") },
            confirmButton = {
                Button(
                    onClick = {
                        val remaining = data
                            .filterNot { it.id == item.id }
                            .map {
                                if (it.parentId == item.id)
                                    it.copy(parentId = null)
                                else it
                            }
                        if (commit(remaining)) deleting = null
                    }
                ) {
                    Text("删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) {
                    Text("取消")
                }
            }
        )
    }
}

// END OF MainActivity.kt

