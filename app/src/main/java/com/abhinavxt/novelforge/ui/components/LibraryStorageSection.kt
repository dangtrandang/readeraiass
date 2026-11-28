package com.abhinavxt.novelforge.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.LibraryStorage
import com.abhinavxt.novelforge.data.LibraryStorage.State
import com.abhinavxt.novelforge.data.database.DatabaseCompactor
import com.abhinavxt.novelforge.data.epub.LocalBookArchive.BulkArchiveSummary

/**
 * Settings → Storage: how big the database is, and the two library-wide
 * jobs that make it smaller. The jobs live in [LibraryStorage], so leaving
 * this screen mid-run and coming back shows the run still going.
 */
@Composable
fun LibraryStorageSection(storage: LibraryStorage) {
    val state by storage.state.collectAsState()
    val usage by storage.usage.collectAsState()
    var confirmArchiveAll by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { storage.refreshUsage() }

    Text(
        text = "Bộ nhớ",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold
    )
    Spacer(modifier = Modifier.height(8.dp))
    Text(
        text = "Sách đã nhập sẽ lưu một bản sao văn bản trong ứng dụng. Lưu trữ (Archive) " +
                "sẽ bỏ bản sao đó và đọc lại từ tệp gốc khi bạn mở sách. " +
                "Tiến độ đọc, dấu trang và đánh dấu vẫn được giữ nguyên.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(modifier = Modifier.height(16.dp))

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = usage?.let { "Cơ sở dữ liệu thư viện: ${formatSize(it.fileBytes)}" }
                    ?: "Cơ sở dữ liệu thư viện",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium
            )
            usage?.takeIf { it.reclaimableBytes >= MIN_WORTH_MENTIONING }?.let {
                Text(
                    text = "Có thể giải phóng ít nhất ${formatSize(it.reclaimableBytes)} " +
                            "bằng cách nén dữ liệu",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            when (val s = state) {
                State.Idle -> Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { confirmArchiveAll = true }) {
                        Text("Lưu trữ toàn bộ sách đã nhập")
                    }
                    TextButton(onClick = { storage.compact() }) {
                        Text("Nén")
                    }
                }

                is State.Archiving -> {
                    Text(
                        text = if (s.total == 0) "Đang tìm sách đã nhập…"
                        else "Đang lưu trữ ${s.done + 1} / ${s.total}…",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    if (s.total > 0) {
                        LinearProgressIndicator(
                            progress = { s.done.toFloat() / s.total },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Text(
                        text = "Bạn có thể rời khỏi màn hình này; quá trình vẫn tiếp tục.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                    TextButton(onClick = { storage.stop() }) { Text("Dừng") }
                }

                State.Compacting -> {
                    Text(
                        text = "Đang nén cơ sở dữ liệu… Với thư viện lớn " +
                                "quá trình này có thể mất một hoặc hai phút.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                is State.Finished -> {
                    Text(
                        text = describeStorageRun(s.archive, s.compaction),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    TextButton(onClick = { storage.acknowledge() }) { Text("OK") }
                }
            }
        }
    }

    if (confirmArchiveAll) {
        AlertDialog(
            onDismissRequest = { confirmArchiveAll = false },
            title = { Text("Lưu trữ toàn bộ sách đã nhập?") },
            text = {
                Text(
                    "Mỗi cuốn sách sẽ được kiểm tra tệp gốc trước. Sách bị thiếu tệp " +
                            "hoặc tệp đã thay đổi sẽ được giữ nguyên.\n\n" +
                            "Sách đã lưu trữ sẽ mở chậm hơn một chút ở lần đầu, " +
                            "và tìm kiếm sẽ không thấy nội dung cho đến khi mở lại. " +
                            "Sách từ nguồn trực tuyến không bị ảnh hưởng."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmArchiveAll = false
                    storage.archiveAllAndCompact()
                }) { Text("Lưu trữ tất cả") }
            },
            dismissButton = {
                TextButton(onClick = { confirmArchiveAll = false }) { Text("Hủy") }
            }
        )
    }
}

/** Below this, "can be reclaimed" is noise: every database has a few free pages. */
private const val MIN_WORTH_MENTIONING = 1_048_576L

internal fun describeStorageRun(
    archive: BulkArchiveSummary?,
    compaction: DatabaseCompactor.Result
): String = buildList {
    archive?.let { a ->
        add(
            when (a.archived) {
                0 -> "Không có sách nào cần lưu trữ."
                else -> "Đã lưu trữ ${books(a.archived)}."
            }
        )
        if (a.skipped > 0) {
            val reasons = buildList {
                if (a.unavailable > 0) add("${a.unavailable} bị thiếu hoặc không đọc được tệp")
                if (a.changed > 0) add("${a.changed} có tệp đã thay đổi sau khi nhập")
                if (a.noFile > 0) add("${a.noFile} chưa ghi nhận tệp gốc")
            }
            add("Giữ nguyên ${books(a.skipped)}: ${reasons.joinToString(", ")}.")
            if (a.noFile > 0) {
                add("Nhập lại tệp sách để liên kết và có thể lưu trữ.")
            }
        }
        if (a.stopped) add("Đã dừng sớm. Chạy lại để tiếp tục từ chỗ dừng.")
    }
    when (compaction) {
        is DatabaseCompactor.Result.Compacted -> {
            add(
                if (compaction.freedBytes >= MIN_WORTH_MENTIONING) {
                    "Cơ sở dữ liệu giảm được ${formatSize(compaction.freedBytes)}, " +
                            "còn ${formatSize(compaction.afterBytes)}."
                } else {
                    "Cơ sở dữ liệu đã gọn sẵn (${formatSize(compaction.afterBytes)})."
                }
            )
            compaction.vacuumSkipped?.let { add("Chỉ nén được một phần: $it.") }
        }
        is DatabaseCompactor.Result.Failed ->
            add("Không thể nén cơ sở dữ liệu (${compaction.message}). Không có dữ liệu nào bị mất.")
    }
}.joinToString(" ")

private fun books(n: Int) = "$n sách"
