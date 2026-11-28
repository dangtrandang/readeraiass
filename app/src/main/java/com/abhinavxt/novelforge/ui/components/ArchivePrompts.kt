package com.abhinavxt.novelforge.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.epub.LocalBookArchive.ArchiveResult
import com.abhinavxt.novelforge.data.epub.LocalBookArchive.RestoreResult

/**
 * Why an archived book could not come back on its own, in terms of what the
 * user can do about it. Shared by the reader and the library so the same
 * situation is explained the same way wherever it is met.
 */
sealed interface ArchiveProblem {
    /** No file was ever recorded — imported before files were remembered. */
    data object NoFile : ArchiveProblem

    /** The recorded file is gone, moved, or unreadable. */
    data class FileMissing(val detail: String) : ArchiveProblem

    /** The file reads, but not as the chapters that were archived. */
    data class TextChanged(val fileChapters: Int, val libraryChapters: Int) : ArchiveProblem

    val title: String
        get() = when (this) {
            NoFile -> "Tệp của sách này ở đâu?"
            is FileMissing -> "Không thể mở tệp của sách này"
            is TextChanged -> "Tệp này đã thay đổi"
        }

    val message: String
        get() = when (this) {
            NoFile ->
                "Văn bản của sách này đã được lưu trữ để tiết kiệm dung lượng, nhưng ứng dụng " +
                        "không biết tệp gốc ở đâu. Hãy chọn tệp để khôi phục lại."
            is FileMissing ->
                "Văn bản của sách này đã được lưu trữ để tiết kiệm dung lượng, nhưng không thể " +
                        "mở tệp gốc: $detail. Hãy chọn lại tệp để khôi phục sách."
            is TextChanged ->
                "Tệp này không khớp với cuốn sách bạn đã lưu trữ" +
                        (if (fileChapters != libraryChapters) {
                            " (tệp có $fileChapters chương, sách trước đó có $libraryChapters chương)"
                        } else "") +
                        ". Tệp có thể đã bị chỉnh sửa hoặc là phiên bản khác. " +
                        "Vẫn khôi phục có thể làm lệch dấu trang, đánh dấu " +
                        "và vị trí đọc của bạn."
        }

    /** Only a changed file can be accepted as is; the others need a file first. */
    val canRestoreAnyway: Boolean get() = this is TextChanged
}

/** The problem a restore ran into, or null if it needs no user decision. */
fun RestoreResult.toProblem(): ArchiveProblem? = when (this) {
    RestoreResult.NeedsFile -> ArchiveProblem.NoFile
    is RestoreResult.FileUnavailable -> ArchiveProblem.FileMissing(message)
    is RestoreResult.DifferentText -> ArchiveProblem.TextChanged(fileChapters, libraryChapters)
    else -> null
}

/** One line for a toast or snackbar after an archive attempt. */
fun ArchiveResult.describe(title: String): String = when (this) {
    is ArchiveResult.Archived ->
        "Đã lưu trữ \"$title\" — giải phóng khoảng ${formatSize(freedBytes)}"
    ArchiveResult.AlreadyArchived -> "\"$title\" đã được lưu trữ sẵn"
    ArchiveResult.NotLocal -> "Chỉ có thể lưu trữ sách nhập từ thiết bị"
    ArchiveResult.NoFile ->
        "Không thể lưu trữ \"$title\": ứng dụng không biết tệp gốc. " +
                "Hãy nhập lại tệp để liên kết rồi lưu trữ."
    is ArchiveResult.FileUnavailable ->
        "Không thể lưu trữ \"$title\": $message"
    ArchiveResult.FileChanged ->
        "Không thể lưu trữ \"$title\": tệp gốc không còn khớp với sách, " +
                "nên không thể khôi phục chính xác"
    ArchiveResult.NotFound -> "Không tìm thấy sách"
}

internal fun formatSize(bytes: Long): String = when {
    bytes >= 1_073_741_824 -> "%.1f GB".format(bytes / 1_073_741_824.0)
    bytes >= 1_048_576 -> "%.1f MB".format(bytes / 1_048_576.0)
    bytes >= 1024 -> "${bytes / 1024} KB"
    else -> "$bytes B"
}

/**
 * The explanation and its actions, without a container — the reader shows it
 * full screen in place of the chapter, the library inside a dialog.
 */
@Composable
fun ArchiveProblemContent(
    problem: ArchiveProblem,
    onLocateFile: () -> Unit,
    onRestoreAnyway: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = problem.title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        Text(
            text = problem.message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Button(onClick = onLocateFile, modifier = Modifier.fillMaxWidth()) {
            Text("Chọn tệp")
        }
        if (problem.canRestoreAnyway) {
            OutlinedButton(onClick = onRestoreAnyway, modifier = Modifier.fillMaxWidth()) {
                Text("Vẫn khôi phục")
            }
        }
    }
}

@Composable
fun ArchiveProblemDialog(
    problem: ArchiveProblem,
    onLocateFile: () -> Unit,
    onRestoreAnyway: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            ArchiveProblemContent(
                problem = problem,
                onLocateFile = onLocateFile,
                onRestoreAnyway = onRestoreAnyway
            )
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Để sau") } }
    )
}
