package com.abhinavxt.novelforge.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.tts.CastVoice
import com.abhinavxt.novelforge.data.tts.CastVoices
import com.abhinavxt.novelforge.data.tts.Speakers
import com.abhinavxt.novelforge.data.tts.VoiceCast
import com.abhinavxt.novelforge.data.tts.VoiceCasting

/**
 * Who reads what in this book, with the voices of the active engine (a multi-speaker model's speakers,
 * other downloaded Piper voices, or installed system voices): the narrator, each character from the
 * codex, and anyone the app can't tell. Saved as it changes; used from the next play.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CharacterVoicesSheet(
    novelId: String,
    voices: CastVoices,
    casting: VoiceCasting,
    onDismiss: () -> Unit
) {
    val speakers = voices.voices
    var cast by remember(novelId, voices.key) { mutableStateOf(casting.load(novelId, voices.key)) }
    // For engines whose narrator is just the chosen voice, that voice is the narrator in the cast.
    val narrator = if (voices.narratorPickable) cast.narrator else voices.narrator
    var characters by remember { mutableStateOf<List<String>?>(null) }
    var genders by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    LaunchedEffect(novelId) {
        characters = casting.characters(novelId)
        genders = casting.genders(novelId)
    }
    fun update(new: VoiceCast) {
        cast = new
        casting.save(novelId, voices.key, new)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Text("Giọng đọc nhân vật", style = MaterialTheme.typography.titleLarge)
            }
            if (voices.narratorPickable) {
                item {
                    VoiceRow("Người dẫn truyện", speakers, cast.narrator, allowNone = false) { update(cast.copy(narrator = it ?: "0")) }
                }
            } else {
                item {
                    Text(
                        "Người dẫn truyện dùng giọng bạn đã chọn để đọc; hãy chọn giọng cho từng nhân vật bên dưới.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Gán giọng riêng cho nhân vật", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Lời thoại sẽ được đọc bằng giọng nhân vật khi văn bản ghi rõ người nói " +
                                "(\"Lâm nói\") hoặc chỉ có một nhân vật trong đoạn. Áp dụng từ lần phát tiếp theo.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = cast.enabled, onCheckedChange = { update(cast.copy(enabled = it)) })
                }
            }
            if (cast.enabled) {
                item {
                    VoiceRow("Nhân vật khác", speakers, cast.otherDialogue, allowNone = true) { update(cast.copy(otherDialogue = it)) }
                }
                val list = characters
                when {
                    list == null -> Unit
                    list.isEmpty() -> item {
                        Text(
                            "Chưa có nhân vật nào. Hãy mở từ điển nhân vật (Codex) và quét truyện, sau đó quay lại.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    else -> {
                        item {
                            OutlinedButton(
                                onClick = {
                                    update(cast.copy(characters = Speakers.autoCastVoices(list, genders, speakers, narrator)))
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Tự động phân giọng cho tất cả") }
                            if (genders.isEmpty()) {
                                Text(
                                    "Truyện đã dịch sẽ nhận diện giới tính từ bảng thuật ngữ; tại đây bạn có thể chỉnh thủ công.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        items(list, key = { it }) { name ->
                            VoiceRow(name, speakers, cast.characters[name], allowNone = true) { id ->
                                update(cast.copy(characters = if (id == null) cast.characters - name else cast.characters + (name to id)))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceRow(label: String, speakers: List<CastVoice>, current: String?, allowNone: Boolean, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box {
            TextButton(onClick = { open = true }) {
                Text(com.abhinavxt.novelforge.data.tts.Speakers.pickLabel(speakers, current), maxLines = 1)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                if (allowNone) DropdownMenuItem(text = { Text("Giọng người dẫn truyện") }, onClick = { open = false; onPick(null) })
                speakers.forEach { speaker ->
                    DropdownMenuItem(text = { Text(speaker.label) }, onClick = { open = false; onPick(speaker.id) })
                }
            }
        }
    }
}
