package com.abhinavxt.novelforge.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.data.TextReplacementManager
import com.abhinavxt.novelforge.data.ai.memory.NovelMemoryEntity
import com.abhinavxt.novelforge.data.ai.memory.NovelMemoryUpdater
import com.abhinavxt.novelforge.data.database.GlossaryTermEntity
import com.abhinavxt.novelforge.data.translation.Glossary
import com.abhinavxt.novelforge.data.translation.TranslationConfig
import com.abhinavxt.novelforge.data.translation.TranslationEngine
import com.abhinavxt.novelforge.data.translation.TranslationManager
import kotlinx.coroutines.launch

/**
 * One book's translation: the switch, translating what's downloaded, the glossary, and undoing it all.
 * [onChanged] runs after anything that changes the text on screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranslationSheet(
    novelId: String,
    manager: TranslationManager,
    config: TranslationConfig,
    onChanged: () -> Unit,
    onDismiss: () -> Unit,
    currentChapterId: String? = null,
    isCurrentChapterTranslated: Boolean = false,
    onEnsurePrepared: (suspend () -> Unit)? = null,
    onRetranslateCurrentChapter: (() -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val on by manager.observeTranslateOn(novelId).collectAsState(initial = false)
    val glossary by manager.observeGlossary(novelId).collectAsState(initial = emptyList())
    val bulk by manager.bulk.collectAsState()
    val progress = bulk?.takeIf { it.novelId == novelId }
    // A finished "translate downloaded chapters" run changed text and titles.
    var bulkWasRunning by remember { mutableStateOf(false) }
    LaunchedEffect(progress?.running) {
        if (progress?.running == true) bulkWasRunning = true
        else if (bulkWasRunning && progress?.paused != true) {
            bulkWasRunning = false
            onChanged()
        }
    }
    var untranslated by remember { mutableIntStateOf(0) }
    var translatedCount by remember { mutableIntStateOf(0) }
    var totalChapters by remember { mutableIntStateOf(0) }
    var showGlossary by remember { mutableStateOf(false) }
    var showMemoryDialog by remember { mutableStateOf(false) }
    var showRangeDialog by remember { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf(false) }
    var confirmRetranslateAll by remember { mutableStateOf(false) }

    val app = LocalContext.current.applicationContext as? NovelReaderApplication
    val memoryStore = app?.novelMemoryStore
    val memoryUpdater = app?.novelMemoryUpdater
    val textReplacements = app?.textReplacements
    val memory by remember(novelId, memoryStore) {
        memoryStore?.observe(novelId) ?: kotlinx.coroutines.flow.flowOf(null)
    }.collectAsState(initial = null)

    LaunchedEffect(novelId, progress?.done, progress?.running, progress?.paused) {
        untranslated = manager.untranslatedChapters(novelId).size
        translatedCount = manager.translatedChaptersCount(novelId)
        totalChapters = manager.totalChaptersCount(novelId)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Dịch truyện", style = MaterialTheme.typography.titleLarge)
            val engine = when (config.engine) {
                TranslationEngine.AI -> "${config.provider.label} · ${config.model.ifBlank { "chưa chọn model" }}"
                TranslationEngine.ON_DEVICE -> "Trên thiết bị"
            }
            Text(
                "Dịch sang ${config.targetLanguageName} bằng $engine. Đổi trong Cài đặt → Dịch truyện.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Prominent 1-tap button right at the top when opened from inside a chapter!
            if (currentChapterId != null && onRetranslateCurrentChapter != null) {
                Button(
                    onClick = {
                        onDismiss()
                        onRetranslateCurrentChapter()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (isCurrentChapterTranslated)
                            "Dịch lại chương đang đọc bằng AI"
                        else
                            "Dịch ngay chương đang đọc bằng AI"
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Tự động dịch khi mở chương", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Mỗi chương sẽ được dịch khi bạn mở và lưu lại để không tốn phí dịch lại. " +
                            "Hoạt động với cả chương gốc và bản dịch máy tiếng Anh.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = on, onCheckedChange = { checked ->
                    scope.launch {
                        if (checked) onEnsurePrepared?.invoke()
                        manager.setTranslateOn(novelId, checked)
                        onChanged()
                    }
                })
            }

            if (progress?.running == true || progress?.paused == true) {
                val isPaused = progress.paused
                Text(
                    if (isPaused) "Đã tạm dừng dịch (${progress.done} / ${progress.total} chương)"
                    else "Đang dịch ${progress.done} / ${progress.total} chương…",
                    style = MaterialTheme.typography.bodyMedium
                )
                LinearProgressIndicator(
                    progress = { if (progress.total == 0) 0f else progress.done.toFloat() / progress.total },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = { if (isPaused) manager.resumeBulk() else manager.pauseBulk() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (isPaused) "Tiếp tục" else "Tạm dừng")
                    }
                    OutlinedButton(
                        onClick = manager::stopBulk,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Dừng hẳn", color = MaterialTheme.colorScheme.error)
                    }
                }
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                onEnsurePrepared?.invoke()
                                totalChapters = manager.totalChaptersCount(novelId)
                                showRangeDialog = true
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Dịch theo khoảng")
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                onEnsurePrepared?.invoke()
                                manager.translateStoredChapters(novelId)
                            }
                        },
                        enabled = untranslated > 0,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (untranslated > 0) "Dịch đã tải ($untranslated)" else "Đã dịch hết chương tải")
                    }
                }
                if (translatedCount > 0) {
                    TextButton(
                        onClick = { confirmRetranslateAll = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Dịch lại toàn bộ $translatedCount chương đã dịch")
                    }
                }
                progress?.error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(selected = false, onClick = { showMemoryDialog = true })
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Trí nhớ truyện & Prompt", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (memory == null || memory!!.isEmpty())
                            "Thể loại, văn phong, tóm tắt cốt truyện & prompt riêng (nhấn để sửa hoặc tạo bằng AI)"
                        else
                            listOfNotNull(
                                memory?.genre?.takeIf { it.isNotBlank() },
                                if (!memory?.storySummary.isNullOrBlank()) "Đã có tóm tắt" else null,
                                if (!memory?.customSystemPrompt.isNullOrBlank()) "Có prompt riêng" else null
                            ).joinToString(" · ").ifBlank { "Đã cấu hình" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(selected = false, onClick = { showGlossary = true })
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Thuật ngữ", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (glossary.isEmpty()) "Tên riêng và thuật ngữ sẽ tự cập nhật khi dịch chương"
                        else "${glossary.size} tên riêng và thuật ngữ, luôn được dịch nhất quán",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            TextButton(onClick = { confirmRestore = true }) {
                Text("Khôi phục văn bản gốc", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    if (showMemoryDialog && memoryStore != null) {
        NovelMemoryEditorDialog(
            novelId = novelId,
            initial = memory,
            targetLanguageName = config.targetLanguageName,
            updater = memoryUpdater,
            onSave = { updated ->
                scope.launch {
                    memoryStore.save(updated)
                    showMemoryDialog = false
                }
            },
            onDismiss = { showMemoryDialog = false }
        )
    }

    if (showGlossary) {
        GlossarySheet(
            novelId = novelId,
            terms = glossary,
            textReplacements = textReplacements,
            onSave = { scope.launch { manager.saveTerm(it.copy(novelId = novelId)) } },
            onAppliedReplacement = onChanged,
            onDelete = { id -> scope.launch { manager.deleteTerm(id) } },
            onDismiss = { showGlossary = false }
        )
    }

    if (showRangeDialog) {
        val maxChap = totalChapters.coerceAtLeast(1)
        var fromText by remember(maxChap) { mutableStateOf("1") }
        var toText by remember(maxChap) { mutableStateOf(minOf(maxChap, 10).toString()) }
        var forceRetranslateRange by remember { mutableStateOf(false) }

        val fromVal = (fromText.toIntOrNull() ?: 1).coerceIn(1, maxChap)
        val toVal = (toText.toIntOrNull() ?: fromVal).coerceIn(fromVal, maxChap)

        AlertDialog(
            onDismissRequest = { showRangeDialog = false },
            title = { Text("Dịch theo khoảng chương") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Chọn khoảng chương muốn dịch (1–$maxChap). Chương chưa tải sẽ được tự động tải về rồi dịch.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = fromText,
                            onValueChange = { fromText = it.filter { c -> c.isDigit() } },
                            label = { Text("Từ chương") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Text("đến")
                        OutlinedTextField(
                            value = toText,
                            onValueChange = { toText = it.filter { c -> c.isDigit() } },
                            label = { Text("Đến chương") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(
                        "Đã chọn ${toVal - fromVal + 1} chương (Chương $fromVal → $toVal)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = forceRetranslateRange,
                                onClick = { forceRetranslateRange = !forceRetranslateRange }
                            ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = forceRetranslateRange,
                            onCheckedChange = { forceRetranslateRange = it }
                        )
                        Text(
                            "Dịch lại cả những chương đã dịch trong khoảng này",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRangeDialog = false
                        manager.translateChapterRange(
                            novelId = novelId,
                            fromChapter = fromVal,
                            toChapter = toVal,
                            forceRetranslate = forceRetranslateRange
                        )
                    }
                ) { Text("Bắt đầu dịch") }
            },
            dismissButton = {
                TextButton(onClick = { showRangeDialog = false }) { Text("Hủy") }
            }
        )
    }

    if (confirmRetranslateAll) {
        AlertDialog(
            onDismissRequest = { confirmRetranslateAll = false },
            title = { Text("Dịch lại $translatedCount chương đã dịch?") },
            text = { Text("App sẽ giữ nguyên bản gốc và gọi AI dịch lại toàn bộ $translatedCount chương đã dịch theo Trí nhớ truyện & Thuật ngữ mới nhất. Thao tác này sẽ tiêu tốn lượt/chi phí API.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRetranslateAll = false
                    manager.retranslateTranslatedChapters(novelId)
                }) { Text("Dịch lại") }
            },
            dismissButton = { TextButton(onClick = { confirmRetranslateAll = false }) { Text("Hủy") } }
        )
    }

    if (confirmRestore) {
        AlertDialog(
            onDismissRequest = { confirmRestore = false },
            title = { Text("Khôi phục văn bản gốc?") },
            text = { Text("Các chương đã dịch sẽ trở về văn bản gốc và tắt dịch cho truyện này. Thuật ngữ vẫn được giữ lại. Dịch lại sẽ tốn phí lại.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRestore = false
                    scope.launch {
                        manager.stopBulk()
                        manager.setTranslateOn(novelId, false)
                        manager.restoreBook(novelId)
                        untranslated = manager.untranslatedChapters(novelId).size
                        translatedCount = manager.translatedChaptersCount(novelId)
                        onChanged()
                    }
                }) { Text("Khôi phục") }
            },
            dismissButton = { TextButton(onClick = { confirmRestore = false }) { Text("Hủy") } }
        )
    }
}

/** The book's glossary: tap a term to edit it, or add one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GlossarySheet(
    novelId: String,
    terms: List<GlossaryTermEntity>,
    textReplacements: TextReplacementManager?,
    onSave: (GlossaryTermEntity) -> Unit,
    onAppliedReplacement: () -> Unit,
    onDelete: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<GlossaryTermEntity?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Thuật ngữ", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = { editing = GlossaryTermEntity(novelId = "", source = "", target = "") }) {
                Icon(Icons.Default.Add, contentDescription = "Thêm thuật ngữ")
            }
        }
        Text(
            "Áp dụng cho chương dịch mới và tự động hậu kiểm tên sai. Khi sửa tên ở đây, bạn có thể áp dụng ngay cho các chương đã dịch hoặc bấm Dịch lại.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp)
        )
        Spacer(Modifier.height(8.dp))
        if (terms.isEmpty()) {
            Text(
                "Chưa có thuật ngữ nào.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp)
            )
        } else {
            LazyColumn(Modifier.padding(bottom = 24.dp)) {
                items(terms, key = { it.id }) { term ->
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(selected = false, onClick = { editing = term })
                                .padding(start = 24.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("${term.source} → ${term.target}", style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (term.note.isNotBlank()) {
                                    Text(term.note, style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            IconButton(onClick = { onDelete(term.id) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Xóa", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                        HorizontalDivider(Modifier.padding(horizontal = 24.dp))
                    }
                }
            }
        }
    }

    editing?.let { term ->
        val oldTarget = term.target.trim()
        var source by remember(term) { mutableStateOf(term.source) }
        var target by remember(term) { mutableStateOf(term.target) }
        var note by remember(term) { mutableStateOf(term.note) }
        val replaceFrom = when {
            oldTarget.isNotBlank() && !oldTarget.equals(target.trim(), ignoreCase = true) -> oldTarget
            source.isNotBlank() && !Glossary.hasCjk(source.trim()) && !source.trim().equals(target.trim(), ignoreCase = true) -> source.trim()
            else -> ""
        }
        val canApplyNow = textReplacements != null && replaceFrom.isNotBlank() && target.isNotBlank()
        var applyToExisting by remember(term) { mutableStateOf(true) }

        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (term.id == 0L) "Thêm thuật ngữ" else "Sửa thuật ngữ") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(source, { source = it }, label = { Text("Từ gốc (chữ gốc hoặc tên sai)") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(target, { target = it }, label = { Text("Dịch thành (tên chuẩn)") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(note, { note = it }, label = { Text("Ghi chú, VD: nữ, cô ấy") }, modifier = Modifier.fillMaxWidth())
                    if (canApplyNow) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(selected = applyToExisting, onClick = { applyToExisting = !applyToExisting }),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = applyToExisting, onCheckedChange = { applyToExisting = it })
                            Text(
                                "Sửa ngay \"$replaceFrom\" → \"${target.trim()}\" trong các chương đã dịch (không tốn API)",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmedTarget = target.trim()
                        onSave(term.copy(source = source, target = trimmedTarget, note = note))
                        if (canApplyNow && applyToExisting) {
                            scope.launch {
                                textReplacements.upsertForNovel(novelId, replaceFrom, trimmedTarget)
                                onAppliedReplacement()
                            }
                        }
                        editing = null
                    },
                    enabled = source.isNotBlank() && target.isNotBlank()
                ) { Text("Lưu") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Hủy") } }
        )
    }
}


@Composable
private fun NovelMemoryEditorDialog(
    novelId: String,
    initial: NovelMemoryEntity?,
    targetLanguageName: String,
    updater: NovelMemoryUpdater?,
    onSave: (NovelMemoryEntity) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var genre by remember(initial) { mutableStateOf(initial?.genre.orEmpty()) }
    var styleGuide by remember(initial) { mutableStateOf(initial?.styleGuide.orEmpty()) }
    var storySummary by remember(initial) { mutableStateOf(initial?.storySummary.orEmpty()) }
    var characterNotes by remember(initial) { mutableStateOf(initial?.characterNotes.orEmpty()) }
    var customPrompt by remember(initial) { mutableStateOf(initial?.customSystemPrompt.orEmpty()) }
    var generating by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Trí nhớ truyện & Prompt") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (updater != null) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                generating = true
                                statusMsg = null
                                when (val res = updater.generateOrUpdate(novelId, targetLanguageName)) {
                                    is NovelMemoryUpdater.UpdateResult.Success -> {
                                        genre = res.memory.genre
                                        styleGuide = res.memory.styleGuide
                                        storySummary = res.memory.storySummary
                                        characterNotes = res.memory.characterNotes
                                        statusMsg = "Đã cập nhật từ các chương đã tải."
                                    }
                                    is NovelMemoryUpdater.UpdateResult.NotConfigured -> {
                                        statusMsg = "Vui lòng cấu hình API key AI trong Cài đặt → Dịch truyện trước."
                                    }
                                    is NovelMemoryUpdater.UpdateResult.Failed -> {
                                        statusMsg = "Thất bại: ${res.message}"
                                    }
                                }
                                generating = false
                            }
                        },
                        enabled = !generating,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (generating) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(if (generating) "Đang phân tích chương…" else "AI tự tạo Trí nhớ truyện")
                    }
                    statusMsg?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }

                OutlinedTextField(
                    value = genre,
                    onValueChange = { genre = it },
                    label = { Text("Thể loại") },
                    placeholder = { Text("Mạt thế, Trọng sinh, Tiên hiệp…") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = styleGuide,
                    onValueChange = { styleGuide = it },
                    label = { Text("Văn phong & Xưng hô") },
                    placeholder = { Text("Văn phong, xưng hô (ta/ngươi, cô/hắn)…") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = storySummary,
                    onValueChange = { storySummary = it },
                    label = { Text("Trí nhớ cốt truyện (Tóm tắt)") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = characterNotes,
                    onValueChange = { characterNotes = it },
                    label = { Text("Nhân vật & Quan hệ") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = customPrompt,
                    onValueChange = { customPrompt = it },
                    label = { Text("System Prompt riêng cho truyện") },
                    placeholder = { Text("Quy tắc bổ sung chỉ áp dụng cho truyện này…") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        NovelMemoryEntity(
                            novelId = novelId,
                            genre = genre,
                            styleGuide = styleGuide,
                            storySummary = storySummary,
                            characterNotes = characterNotes,
                            customSystemPrompt = customPrompt
                        )
                    )
                },
                enabled = !generating
            ) {
                Text("Lưu")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Hủy") }
        }
    )
}
