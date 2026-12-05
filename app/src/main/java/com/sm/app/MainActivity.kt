package com.sm.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

// 简易元素模型：Topic（阅读文章）与 Item（挖空记忆卡）
data class SmElement(
    val id: Long = System.currentTimeMillis(),
    val type: String, // "TOPIC" 或 "ITEM"
    val content: String,
    val answer: String = "",
    val priority: Int = 50
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 获取从外部浏览器/微信分享过来的文本
        val sharedText = if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            intent.getStringExtra(Intent.EXTRA_TEXT)
        } else null

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    SuperMemoPrototypeApp(initialSharedText = sharedText)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SuperMemoPrototypeApp(initialSharedText: String?) {
    var inputText by remember { mutableStateOf(initialSharedText ?: "") }
    val queue = remember {
        mutableStateListOf(
            SmElement(1, "TOPIC", "渐进阅读（Incremental Reading）允许你同时阅读成百上千篇文章，通过不断摘录（Extract）和挖空（Cloze）将知识转化为长期记忆。", priority = 80),
            SmElement(2, "ITEM", "SuperMemo 的核心阅读方法叫做 [...]（Incremental Reading）。", answer = "渐进阅读", priority = 90)
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("SuperMemo 渐进学习原型", fontWeight = FontWeight.Bold) })
        }
    ) { padding ->
        Column(modifier = Modifier.padding(padding).padding(16.dp)) {
            // 1. 快速导入区
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                label = { Text("粘贴文章或核心句子进行导入") },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (inputText.isNotBlank()) {
                        queue.add(0, SmElement(type = "TOPIC", content = inputText))
                        inputText = ""
                    }
                }) {
                    Text("导入为 Topic")
                }
                OutlinedButton(onClick = {
                    if (inputText.isNotBlank()) {
                        queue.add(0, SmElement(type = "ITEM", content = "重点记忆：[...]", answer = inputText))
                        inputText = ""
                    }
                }) {
                    Text("直接制卡 (Cloze)")
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            Text("当前学习队列 (${queue.size} 项)", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(8.dp))

            // 2. 队列展示区
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(queue) { item ->
                    var showAnswer by remember { mutableStateOf(false) }
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = "[${item.type}] 优先级: ${item.priority}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(text = item.content, style = MaterialTheme.typography.bodyLarge)

                            if (item.type == "ITEM") {
                                Spacer(modifier = Modifier.height(8.dp))
                                if (showAnswer) {
                                    Text("答案：${item.answer}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.secondary)
                                } else {
                                    TextButton(onClick = { showAnswer = true }) { Text("显示答案") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
