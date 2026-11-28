package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Where each feature lives. Each line names the control a reader has to find. */
private val sections = listOf(
    "Tìm truyện" to "Tab Tìm kiếm cho phép tìm cùng lúc trên mọi nguồn hoặc một nguồn bạn chọn. Chạm kết quả để xem thông tin truyện rồi thêm vào thư viện.",
    "Thêm nguồn" to "Vào Cài đặt → Plugin nguồn để cài thêm nguồn từ kho chính thức hoặc từ tệp plugin của riêng bạn.",
    "Sách của bạn" to "Vào Thư viện → + → Nhập tệp sách để mở tệp EPUB, văn bản và Markdown. Menu này cũng hỗ trợ lưu trang web, tìm trên Anna's Archive và duyệt danh mục sách.",
    "Đọc ngoại tuyến" to "Trong trang chi tiết truyện, nhấn Tải xuống để lưu toàn bộ chương về máy.",
    "Đọc thành tiếng" to "Trong trình đọc, nhấn biểu tượng tai nghe để nghe đọc chương. Với giọng đa nhân vật, mục Giọng nhân vật sẽ gán giọng riêng cho từng nhân vật.",
    "Sách nói" to "Trong trang chi tiết truyện, chọn Xuất để chuyển chương thành tệp âm thanh. Khi đã xuất đủ, bạn có thể gộp thành một tệp sách nói M4B duy nhất.",
    "Từ điển truyện" to "Nút nhóm nhân vật trên trang truyện liệt kê các nhân vật, đồng thời ẩn những người bạn chưa đọc tới. Chọn một tên khi đọc và nhấn Tra nghĩa để xem thẻ thông tin.",
    "Dịch truyện" to "Chọn công cụ dịch trong Cài đặt → Dịch thuật, sau đó dùng nút dịch ở trang chi tiết truyện. Mỗi truyện có bảng thuật ngữ riêng giúp tên riêng luôn nhất quán.",
    "Tìm kiếm, ghi chú đoạn, từ vựng" to "Thanh trên cùng của Thư viện cho phép tìm trong sách đã tải, xem mọi ghi chú đoạn và ôn tập từ vựng bằng thẻ ghi nhớ. Lưu từ mới từ mục Tra nghĩa khi đang đọc.",
    "Thống kê và mục tiêu" to "Cài đặt → Thống kê đọc hiển thị thời gian đọc, chuỗi ngày đọc và cho phép đặt mục tiêu hằng ngày.",
    "Quyền riêng tư" to "Cài đặt → Quyền riêng tư có khóa ứng dụng và chế độ ẩn danh, giúp việc đọc không lưu vào lịch sử và thống kê.",
    "Màn hình E-ink" to "Cài đặt → Giao diện → Chế độ E-ink sẽ tắt hiệu ứng chuyển động và chuyển sang nền trắng chữ đen.",
    "Sao lưu" to "Cài đặt → Sao lưu & Khôi phục lưu thư viện, tiến độ đọc và cài đặt ra tệp để bạn khôi phục trên bất kỳ máy nào.",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuideScreen(onBackClick: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Hướng dẫn") },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        ) {
            items(sections) { (title, text) ->
                Column(Modifier.padding(vertical = 10.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
