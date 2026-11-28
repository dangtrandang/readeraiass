package com.abhinavxt.novelforge.ui.components

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.ui.viewmodel.SyncViewModel

/** Settings -> Sync: the reader's own WebDAV folder. No NovelForge server is involved. */
@Composable
fun SyncSettingsSection(viewModel: SyncViewModel) {
    val s by viewModel.state.collectAsState()
    var showPassword by remember { mutableStateOf(false) }
    var confirmDisconnect by remember { mutableStateOf(false) }
    var showWhat by remember { mutableStateOf(false) }
    // A background sync may have paused sync since this screen was built.
    LaunchedEffect(Unit) { viewModel.refreshStatus() }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Đồng bộ thư viện, vị trí đọc, dấu trang và ghi chú giữa các thiết bị của bạn. " +
                "Sử dụng thư mục WebDAV do bạn tự cung cấp (như Nextcloud hoặc NAS). Không có máy chủ NovelForge.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        OutlinedTextField(
            value = s.serverUrl,
            onValueChange = viewModel::onServerUrlChange,
            label = { Text("Địa chỉ máy chủ") },
            placeholder = { Text("https://cloud.example.com/remote.php/dav/files/NAME/") },
            supportingText = { Text(s.urlError ?: "Phải bắt đầu bằng https://") },
            isError = s.urlError != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = s.username,
            onValueChange = viewModel::onUsernameChange,
            label = { Text("Tên đăng nhập") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = s.passwordInput,
            onValueChange = viewModel::onPasswordChange,
            label = { Text("Mật khẩu") },
            placeholder = { if (s.passwordSaved) Text("Đã lưu trên thiết bị này") },
            supportingText = {
                Text(
                    if (s.passwordSaved) "Để trống để giữ nguyên mật khẩu đã lưu. Được lưu mã hóa và không nằm trong bản sao lưu."
                    else "Được lưu mã hóa trên điện thoại này và không nằm trong bản sao lưu."
                )
            },
            singleLine = true,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                IconButton(onClick = { showPassword = !showPassword }) {
                    Icon(
                        if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = if (showPassword) "Ẩn mật khẩu" else "Hiện mật khẩu"
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = s.deviceName,
            onValueChange = viewModel::onDeviceNameChange,
            label = { Text("Tên thiết bị") },
            supportingText = { Text("Hiển thị trên các thiết bị khác của bạn.") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        if (s.pinnedFingerprint != null) {
            Text(
                "Chứng chỉ tin cậy: ${s.pinnedFingerprint}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = viewModel::forgetCertificate) { Text("Ngừng tin cậy chứng chỉ này") }
        }

        s.message?.let {
            Text(
                it.text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (it.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = viewModel::testConnection, enabled = !s.busy) { Text("Kiểm tra kết nối") }
            Button(onClick = viewModel::save, enabled = !s.busy) { Text(if (s.connected) "Lưu" else "Lưu và đồng bộ") }
        }
        if (s.connected) {
            OutlinedButton(onClick = viewModel::syncNow, enabled = !s.busy) {
                Text(if (s.busy) "Đang đồng bộ..." else "Đồng bộ ngay")
            }
            Text(
                if (s.lastSyncTime > 0L) {
                    "Đồng bộ lần cuối " + DateUtils.getRelativeTimeSpanString(s.lastSyncTime) +
                        if (s.lastResult.isNotBlank()) ". ${s.lastResult}" else ""
                } else if (s.lastResult.isNotBlank()) s.lastResult else "Chưa đồng bộ",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Tự động đồng bộ", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Khi mở ứng dụng, sau khi ngừng đọc và mỗi 12 giờ.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = s.enabled, onCheckedChange = viewModel::setEnabled)
            }
        }

        if (s.pendingRemoteRemovals > 0 || s.pendingLocalRemovals > 0) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (s.pendingRemoteRemovals > 0) {
                        val n = s.pendingRemoteRemovals
                        Text(
                            "Đồng bộ đang tạm dừng. Thiết bị khác đã xóa $n truyện. " +
                                "Xóa trên thiết bị này hay giữ lại?",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Row {
                            TextButton(onClick = viewModel::removeHere, enabled = !s.busy) { Text("Xóa ở đây") }
                            TextButton(onClick = viewModel::keepThem, enabled = !s.busy) { Text("Giữ lại") }
                        }
                    }
                    if (s.pendingLocalRemovals > 0) {
                        val n = s.pendingLocalRemovals
                        Text(
                            "Đồng bộ đang tạm dừng. Thiết bị này không còn $n truyện " +
                                "đang được đồng bộ. Xóa khỏi các thiết bị khác luôn không? " +
                                "Đồng bộ sẽ tạm dừng cho đến khi bạn chọn.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        TextButton(onClick = viewModel::removeEverywhere, enabled = !s.busy) { Text("Xóa ở mọi nơi") }
                    }
                }
            }
        }

        if (s.skewWarning) {
            Text(
                "Đồng hồ trên một thiết bị của bạn lệch quá 2 phút so với máy chủ. " +
                    "Hãy bật ngày giờ tự động để tránh sai thứ tự đồng bộ.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        s.skippedDevices.forEach {
            Text(
                "Đã bỏ qua $it",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        TextButton(onClick = { showWhat = !showWhat }) {
            Text(if (showWhat) "Ẩn nội dung đồng bộ" else "Những gì được đồng bộ")
        }
        if (showWhat) {
            Text(
                "Được đồng bộ: thư viện, vị trí đọc, dấu trang, đánh dấu, danh mục, giao diện riêng từng truyện và thống kê đọc.\n\n" +
                    "Không đồng bộ: nội dung chương, ảnh bìa, tệp sách, cài đặt đọc chung và API key. " +
                    "Sách nhập thủ công chỉ đồng bộ giữa các thiết bị có cùng tệp.\n\n" +
                    "Chủ máy chủ của bạn có thể đọc tiêu đề, đánh dấu và ghi chú lưu trên đó. " +
                    "Dữ liệu không được mã hóa đầu cuối.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (s.connected) {
            TextButton(onClick = { confirmDisconnect = true }) {
                Text("Ngắt kết nối", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    if (confirmDisconnect) {
        AlertDialog(
            onDismissRequest = { confirmDisconnect = false },
            title = { Text("Ngắt đồng bộ?") },
            text = {
                Text(
                    "Thao tác này sẽ xóa địa chỉ máy chủ và mật khẩu khỏi thiết bị này và tắt đồng bộ. " +
                        "Không có dữ liệu nào bị xóa trên máy chủ hay các thiết bị khác."
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmDisconnect = false; viewModel.disconnect() }) { Text("Ngắt kết nối") }
            },
            dismissButton = { TextButton(onClick = { confirmDisconnect = false }) { Text("Hủy") } }
        )
    }

    s.certificatePrompt?.let { fp ->
        AlertDialog(
            onDismissRequest = viewModel::declineCertificate,
            title = { Text("Tin cậy chứng chỉ này?") },
            text = {
                Text(
                    "Chứng chỉ của máy chủ không được ký bởi tổ chức mà thiết bị này nhận diện. " +
                        "Nếu đây là máy chủ của bạn, hãy kiểm tra dấu vân tay (SHA-256) sau có khớp không:\n\n$fp"
                )
            },
            confirmButton = { TextButton(onClick = viewModel::trustCertificate) { Text("Tin cậy chứng chỉ này") } },
            dismissButton = { TextButton(onClick = viewModel::declineCertificate) { Text("Hủy") } }
        )
    }
}
