package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// ─────────────────────────────────────────────────────────────────
// Split out of the original NovelDetailScreen.kt (Phase 3 refactor).
// Same package, pure move — no behavior change. Declarations used
// across files were promoted private → internal.
// ─────────────────────────────────────────────────────────────────

@Composable
internal fun DownloadRangeDialog(
    totalChapters: Int,
    onConfirm: (from: Int, to: Int) -> Unit,
    onDismiss: () -> Unit,
    title: String = "Tải chương",
    confirmLabel: String = "Tải xuống",
    description: String = "Tải một khoảng chương (1–$totalChapters). Các chương đã tải sẽ được bỏ qua."
) {
    var fromText by remember { mutableStateOf("1") }
    var toText by remember { mutableStateOf(minOf(totalChapters, 20).coerceAtLeast(1).toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = fromText,
                        onValueChange = { fromText = it.filter { c -> c.isDigit() } },
                        label = { Text("Từ") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Text("đến")
                    OutlinedTextField(
                        value = toText,
                        onValueChange = { toText = it.filter { c -> c.isDigit() } },
                        label = { Text("Đến") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                val from = (fromText.toIntOrNull() ?: 1).coerceIn(1, totalChapters)
                val to = (toText.toIntOrNull() ?: totalChapters).coerceIn(from, totalChapters)
                val count = to - from + 1
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Đã chọn $count chương",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val from = (fromText.toIntOrNull() ?: 1).coerceIn(1, totalChapters)
                    val to = (toText.toIntOrNull() ?: totalChapters).coerceIn(from, totalChapters)
                    onConfirm(from, to)
                }
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Hủy") }
        }
    )
}
