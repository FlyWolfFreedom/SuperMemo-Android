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
