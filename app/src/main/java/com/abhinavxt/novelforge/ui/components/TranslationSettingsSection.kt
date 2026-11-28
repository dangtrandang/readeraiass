package com.abhinavxt.novelforge.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.ai.memory.NovelMemoryPromptBuilder
import com.abhinavxt.novelforge.data.translation.AiCompletions
import com.abhinavxt.novelforge.data.translation.AiProvider
import com.abhinavxt.novelforge.data.translation.TranslationEngine
import com.abhinavxt.novelforge.data.translation.TranslationSettings
import com.google.mlkit.nl.translate.TranslateLanguage
import kotlinx.coroutines.launch
import java.util.Locale

/** Settings → Translation: which engine, the AI provider's model and key, and the language to translate into. */
@Composable
fun TranslationSettingsSection(settings: TranslationSettings) {
    val config by settings.config.collectAsState()
    val scope = rememberCoroutineScope()

    val languages = remember {
        TranslateLanguage.getAllLanguages()
            .map { it to Locale.forLanguageTag(it).getDisplayLanguage(Locale.ENGLISH) }
            .sortedBy { it.second }
    }

    var availableModels by remember(config.provider) { mutableStateOf<List<String>>(emptyList()) }
    var loadingModels by remember(config.provider) { mutableStateOf(false) }
    var showModelDialog by remember(config.provider) { mutableStateOf(false) }
    var testingApi by remember(config.provider) { mutableStateOf(false) }
    var statusText by remember(config.provider) { mutableStateOf<String?>(null) }
    var statusIsError by remember(config.provider) { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TranslationEngine.entries.forEach { engine ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(selected = config.engine == engine, onClick = { settings.setEngine(engine) }),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = config.engine == engine, onClick = { settings.setEngine(engine) })
                Column {
                    Text(engine.label, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        when (engine) {
                            TranslationEngine.AI -> "Chất lượng tốt nhất, tự học tên riêng khi dịch. Nội dung chương được gửi tới nhà cung cấp bạn chọn và tính phí theo lượt dùng."
                            TranslationEngine.ON_DEVICE -> "Miễn phí và riêng tư: khoảng 30 MB mỗi ngôn ngữ, tải một lần. Kém mượt hơn với truyện và chỉ áp dụng thuật ngữ, không trau chuốt văn phong."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (config.engine == TranslationEngine.AI) {
            Picker("Nhà cung cấp", config.provider.label, AiProvider.entries.map { it to it.label }) { settings.setProvider(it) }

            var key by remember(config.provider) { mutableStateOf(config.apiKey) }
            OutlinedTextField(
                value = key,
                onValueChange = { key = it; settings.setApiKey(it) },
                label = { Text(if (config.provider == AiProvider.CUSTOM) "API key (nếu cần)" else "API key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth()
            )

            if (config.provider == AiProvider.CUSTOM) {
                var url by remember { mutableStateOf(config.customUrl) }
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it; settings.setCustomUrl(it) },
                    label = { Text("Địa chỉ") },
                    placeholder = { Text("https://example.com/v1") },
                    supportingText = { Text("Endpoint tương thích OpenAI qua https.") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            var model by remember(config.provider) { mutableStateOf(config.model) }
            LaunchedEffect(config.model) {
                if (model != config.model) model = config.model
            }
            OutlinedTextField(
                value = model,
                onValueChange = { model = it; settings.setModel(it) },
                label = { Text("Model") },
                placeholder = { Text(if (config.provider == AiProvider.CLAUDE) "claude-opus-5-5" else "Nhấn Tải model hoặc nhập ID model") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // Action row: Load / Reload Models + Test API Connection
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            loadingModels = true
                            statusText = null
                            val res = AiCompletions.fetchModels(config)
                            loadingModels = false
                            res.onSuccess { list ->
                                availableModels = list
                                statusIsError = false
                                statusText = "Đã tải ${list.size} model từ ${config.provider.label}."
                                if (list.isNotEmpty()) showModelDialog = true
                            }.onFailure { err ->
                                statusIsError = true
                                statusText = "Tải model thất bại: ${err.message}"
                            }
                        }
                    },
                    enabled = !loadingModels && !testingApi,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    if (loadingModels) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (availableModels.isEmpty()) "Tải model" else "Tải lại (${availableModels.size})",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1
                    )
                }

                Button(
                    onClick = {
                        scope.launch {
                            testingApi = true
                            statusText = null
                            val res = AiCompletions.testConnection(config)
                            testingApi = false
                            res.onSuccess { ms ->
                                statusIsError = false
                                statusText = "Đã kết nối tới ${config.model} (${ms} ms)"
                            }.onFailure { err ->
                                statusIsError = true
                                statusText = "Kiểm tra thất bại: ${err.message}"
                            }
                        }
                    },
                    enabled = !testingApi && !loadingModels,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    if (testingApi) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    } else {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("Kiểm tra API", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }

            if (availableModels.isNotEmpty()) {
                TextButton(
                    onClick = { showModelDialog = true },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                ) {
                    Text("Chọn từ ${availableModels.size} model đã tải…")
                }
            }

            statusText?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }

            Text(
                "API key chỉ lưu trên thiết bị này và không nằm trong bản sao lưu.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Global Custom System Prompt (M4)
            var sysPrompt by remember { mutableStateOf(config.customSystemPrompt) }
            LaunchedEffect(config.customSystemPrompt) {
                if (sysPrompt != config.customSystemPrompt) sysPrompt = config.customSystemPrompt
            }
            OutlinedTextField(
                value = sysPrompt,
                onValueChange = { sysPrompt = it; settings.setCustomSystemPrompt(it) },
                label = { Text("Lệnh hệ thống chung (System Prompt) (tùy chọn)") },
                placeholder = { Text("Văn phong, giọng điệu, quy tắc xưng hô áp dụng cho mọi truyện…") },
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = {
                        sysPrompt = NovelMemoryPromptBuilder.VIETNAMESE_NOVEL_PRESET
                        settings.setCustomSystemPrompt(sysPrompt)
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                ) {
                    Text("Mẫu: Truyện Việt")
                }
                if (sysPrompt.isNotBlank()) {
                    TextButton(
                        onClick = {
                            sysPrompt = ""
                            settings.setCustomSystemPrompt("")
                        },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) {
                        Text("Xóa")
                    }
                }
            }
        }

        Picker("Dịch sang", config.targetLanguageName, languages) { settings.setTargetLanguage(it) }
    }

    if (showModelDialog) {
        var filter by remember { mutableStateOf("") }
        val filtered = remember(availableModels, filter) {
            if (filter.isBlank()) availableModels
            else availableModels.filter { it.contains(filter.trim(), ignoreCase = true) }
        }
        AlertDialog(
            onDismissRequest = { showModelDialog = false },
            title = { Text("Chọn Model (${config.provider.label})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = filter,
                        onValueChange = { filter = it },
                        placeholder = { Text("Tìm model…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                        items(filtered) { id ->
                            Text(
                                text = id,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (id == config.model) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        settings.setModel(id)
                                        showModelDialog = false
                                    }
                                    .padding(vertical = 10.dp, horizontal = 4.dp)
                            )
                            HorizontalDivider()
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showModelDialog = false }) { Text("Đóng") }
            }
        )
    }
}

@Composable
private fun <T> Picker(label: String, current: String, options: List<Pair<T, String>>, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Box {
            OutlinedButton(onClick = { open = true }) { Text(current) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { (value, name) ->
                    DropdownMenuItem(text = { Text(name) }, onClick = { open = false; onPick(value) })
                }
            }
        }
    }
}
