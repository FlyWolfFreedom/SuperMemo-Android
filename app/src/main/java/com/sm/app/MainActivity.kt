package com.sm.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

data class SmElement(
    val id: Long = System.currentTimeMillis(),
    val type: String,
    val content: String,
    val answer: String = "",
    val priority: Int = 50,
    val repetitions: Int = 0,
    val intervalDays: Int = 0,
    val easeFactor: Double = 2.5,
    val nextReviewTime: Long = System.currentTimeMillis()
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val sharedText = if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            intent.getStringExtra(Intent.EXTRA_TEXT)
        } else null

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    SuperMemoApp(initialSharedText = sharedText)
                }
            }
        }
    }
}

object StorageHelper {
    private const val FILE_NAME = "supermemo_elements.json"

    fun saveElements(context: Context, list: List<SmElement>) {
        val jsonArray = JSONArray()
        for (item in list) {
            val obj = JSONObject().apply {
                put("id", item.id)
                put("type", item.type)
                put("content", item.content)
                put("answer", item.answer)
                put("priority", item.priority)
                put("repetitions", item.repetitions)
                put("intervalDays", item.intervalDays)
                put("easeFactor", item.easeFactor)
                put("nextReviewTime", item.nextReviewTime)
            }
            jsonArray.put(obj)
        }
        File(context.filesDir, FILE_NAME).writeText(jsonArray.toString())
    }

    fun loadElements(context: Context): List<SmElement> {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return emptyList()
        return try {
            val jsonArray = JSONArray(file.readText())
            val list = mutableListOf<SmElement>()
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                list.add(
                    SmElement(
                        id = obj.getLong("id"),
                        type = obj.getString("type"),
                        content = obj.getString("content"),
                        answer = obj.optString("answer", ""),
                        priority = obj.optInt("priority", 50),
                        repetitions = obj.optInt("repetitions", 0),
                        intervalDays = obj.optInt("intervalDays", 0),
                        easeFactor = obj.optDouble("easeFactor", 2.5),
                        nextReviewTime = obj.optLong("nextReviewTime", System.currentTimeMillis())
                    )
                )
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }
}

fun calculateSm2(item: SmElement, quality: Int): SmElement {
    var reps = item.repetitions
    var interval = item.intervalDays
    var ef = item.easeFactor

    if (quality < 3) {
        reps = 0
        interval = 0
    } else {
        interval = when (reps) {
            0 -> 1
            1 -> 6
            else -> (interval * ef).roundToInt()
        }
        reps += 1
    }

    ef = max(1.3, ef + (0.1 - (5 - quality) * (0.08 + (5 - quality) * 0.02)))
    val nextTime = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(interval.toLong())

    return item.copy(
        repetitions = reps,
        intervalDays = interval,
        easeFactor = ef,
        nextReviewTime = nextTime
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SuperMemoApp(initialSharedText: String?) {
    val context = LocalContext.current
    var inputText by remember { mutableStateOf(initialSharedText ?: "") }
    var selectedTopic by remember { mutableStateOf<SmElement?>(null) }
    var filterMode by remember { mutableStateOf("DUE") }

    val queue = remember {
        mutableStateListOf<SmElement>().apply {
            val saved = StorageHelper.loadElements(context)
            if (saved.isNotEmpty()) {
                addAll(saved)
            } else {
                add(
                    SmElement(
                        id = 1L,
                        type = "TOPIC",
                        content = "渐进阅读（Incremental Reading）允许你同时阅读成百上千篇文章，通过不断摘录（Extract）和挖空（Cloze）将知识转化为长期记忆。",
                        priority = 80
                    )
                )
                add(
                    SmElement(
                        id = 2L,
                        type = "ITEM",
                        content = "SuperMemo 的核心阅读方法叫做 [...]（Incremental Reading）。",
                        answer = "渐进阅读",
                        priority = 90
                    )
                )
            }
        }
    }

    fun syncAndSave() {
        val sorted = queue.sortedWith(
            compareBy<SmElement> { it.nextReviewTime > System.currentTimeMillis() }
                .thenByDescending { it.priority }
        )
        queue.clear()
        queue.addAll(sorted)
        StorageHelper.saveElements(context, queue)
    }

    val now = System.currentTimeMillis()
    val displayList = if (filterMode == "DUE") {
        queue.filter { it.nextReviewTime <= now }
    } else {
        queue.toList()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("SuperMemo 渐进学习", fontWeight = FontWeight.Bold) },
                actions = {
                    TextButton(onClick = {
                        filterMode = if (filterMode == "DUE") "ALL" else "DUE"
                    }) {
                        Text(if (filterMode == "DUE") "显示全部 (${queue.size})" else "仅看今日到期")
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.padding(padding).padding(16.dp)) {
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                label = { Text("粘贴文章，或用 {{关键词}} 直接挖空") },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 4
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (inputText.isNotBlank()) {
                        queue.add(0, SmElement(type = "TOPIC", content = inputText.trim()))
                        inputText = ""
                        syncAndSave()
                    }
                }) {
                    Text("导入为 Topic")
                }
                OutlinedButton(onClick = {
                    if (inputText.isNotBlank()) {
                        val regex = Regex("\\{\\{(.+?)\\}\\}")
                        val match = regex.find(inputText)
                        if (match != null) {
                            val ans = match.groupValues[1]
                            val question = inputText.replace(match.value, "[...]")
                            queue.add(0, SmElement(type = "ITEM", content = question, answer = ans, priority = 85))
                        } else {
                            queue.add(0, SmElement(type = "ITEM", content = "重点记忆：[...]", answer = inputText.trim(), priority = 85))
                        }
                        inputText = ""
                        syncAndSave()
                    }
                }) {
                    Text("直接制卡 (Cloze)")
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = if (filterMode == "DUE") "今日待处理队列 (${displayList.size} 项) · 点击卡片操作" else "全部知识库 (${displayList.size} 项)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.secondary
            )
            Spacer(modifier = Modifier.height(8.dp))

            if (displayList.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("今日学习队列已清空！可以导入新文章或切换查看全部。", color = MaterialTheme.colorScheme.outline)
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(displayList, key = { it.id }) { item ->
                        var showAnswer by remember(item.id) { mutableStateOf(false) }

                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (item.type == "TOPIC") {
                                        selectedTopic = item
                                    } else {
                                        showAnswer = !showAnswer
                                    }
                                }
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
