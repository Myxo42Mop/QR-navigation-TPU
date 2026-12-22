package com.example.qrnavigationapp

import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.qrnavigationapp.ai.GigaChatHttpException
import com.example.qrnavigationapp.ai.MentorPrompt
import com.example.qrnavigationapp.data.ChatMessage
import com.example.qrnavigationapp.data.GigaFileRef
import com.example.qrnavigationapp.data.Lab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private suspend fun readContext(container: AppContainer, labId: String): String? =
    withContext(Dispatchers.IO) {
        container.catalog.textFile(labId)
            .takeIf { it.exists() && it.length() > 0 }
            ?.readText()
    }

private suspend fun resolveGigaFile(container: AppContainer, lab: Lab): String? {
    val cached = container.chats.gigaFile(lab.id)
    if (cached != null && cached.version == lab.version) return cached.id

    val pdf = container.catalog.pdfFile(lab.id)
    if (!pdf.exists()) return null

    val bytes = withContext(Dispatchers.IO) { pdf.readBytes() }
    val uploaded = withContext(Dispatchers.IO) {
        runCatching { container.ai.uploadPdf(bytes, "methodichka-${lab.id}.pdf") }
            .onFailure { Log.w("GigaChat", "Загрузка PDF в хранилище GigaChat не удалась", it) }
            .getOrNull()
    } ?: return null

    container.chats.setGigaFile(lab.id, GigaFileRef(uploaded, lab.version))
    return uploaded
}

@Composable
fun ChatContent(
    lab: Lab?,
    container: AppContainer,
    contentPadding: PaddingValues
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val messages = remember(lab?.id) { mutableStateListOf<ChatMessage>() }
    var input by remember(lab?.id) { mutableStateOf("") }
    var sending by remember(lab?.id) { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(lab?.id) {
        if (lab != null) {
            messages.clear()
            container.chats.clear(lab.id)
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    if (lab == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = "Лабораторная работа не найдена.\nОбновите каталог на главном экране.",
                fontSize = 15.sp,
                color = Color(0xFF4A6B40),
                textAlign = TextAlign.Center,
                lineHeight = 22.sp
            )
        }
        return
    }

    val chatId = lab.id

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .imePadding()
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
        ) {
            if (messages.isEmpty()) {
                item {
                    Text(
                        text = "Привет! Я твой наставник по методичке «${lab.title}».\n\n" +
                            "Задавай вопросы по работе — я не буду давать готовые ответы, " +
                            "а помогу самому прийти к правильному решению.",
                        fontSize = 14.sp,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFF333333),
                        lineHeight = 21.sp
                    )
                }
            }

            items(messages.size) { index ->
                MessageRow(messages[index])
                Spacer(modifier = Modifier.size(16.dp))
            }
        }

        if (sending) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = AppDarkGreen
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = AppDarkGreen,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    if (input.isEmpty()) {
                        Text(
                            text = "Сообщение...",
                            color = Color(0xFFB9DFA9),
                            fontSize = 15.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    BasicTextField(
                        value = input,
                        onValueChange = { input = it },
                        textStyle = TextStyle(
                            color = Color.White,
                            fontSize = 15.sp,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 21.sp
                        ),
                        cursorBrush = SolidColor(Color.White),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Spacer(modifier = Modifier.width(10.dp))

            FloatingActionButton(
                onClick = {
                    val text = input.trim()
                    if (text.isEmpty() || sending) return@FloatingActionButton
                    input = ""
                    val userMessage = ChatMessage("user", text)
                    messages.add(userMessage)
                    sending = true

                    scope.launch {
                        val result = runCatching {
                            val history = messages.toList()
                            val attachmentId = resolveGigaFile(container, lab)
                            if (attachmentId != null) {
                                try {
                                    withContext(Dispatchers.IO) {
                                        container.ai.complete(
                                            MentorPrompt.buildWithAttachment(lab.title),
                                            history,
                                            attachmentId
                                        )
                                    }
                                } catch (e: GigaChatHttpException) {
                                    Log.e("GigaChat", "Чат с вложением отклонён (код ${e.code}): ${e.message}")
                                    if (e.code in intArrayOf(400, 403, 413, 422)) {
                                        withContext(Dispatchers.IO) {
                                            container.ai.complete(
                                                MentorPrompt.build(readContext(container, chatId)),
                                                history,
                                                null
                                            )
                                        }
                                    } else throw e
                                }
                            } else {
                                val txtContext = readContext(container, chatId)
                                if (txtContext == null) {
                                    Log.w("GigaChat", "Методичка не приложена: PDF не загрузился и file.txt отсутствует")
                                    Toast.makeText(
                                        context,
                                        "Методичка не приложена к запросу — ответ будет без контекста",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                                withContext(Dispatchers.IO) {
                                    container.ai.complete(
                                        MentorPrompt.build(txtContext),
                                        history,
                                        null
                                    )
                                }
                            }
                        }
                        result.fold(
                            onSuccess = { reply ->
                                Log.i("GigaChat", "ответ: ${reply.take(400)}")
                                val assistantMessage = ChatMessage("assistant", reply)
                                messages.add(assistantMessage)
                            },
                            onFailure = { e ->
                                Toast.makeText(
                                    context,
                                    "ИИ недоступен: ${e.message}",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        )
                        sending = false
                    }
                },
                containerColor = AppDarkGreen,
                contentColor = Color.White,
                shape = CircleShape,
                elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 4.dp),
                modifier = Modifier.size(56.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Send,
                    contentDescription = "Отправить",
                    modifier = Modifier.size(26.dp)
                )
            }
        }
    }
}

@Composable
private fun MessageRow(message: ChatMessage) {
    val isUser = message.role == "user"
    if (isUser) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.Top
        ) {
            Text(
                text = message.text,
                fontSize = 14.sp,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFF222222),
                lineHeight = 21.sp,
                textAlign = TextAlign.End,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(end = 8.dp)
            )
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFFFCC80)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Person,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(AppDarkGreen),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = message.text,
                fontSize = 14.sp,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFF222222),
                lineHeight = 21.sp,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
