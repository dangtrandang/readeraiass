package com.abhinavxt.novelforge.ui.screens

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.ai.siteanalyzer.AiSiteAnalyzer
import com.abhinavxt.novelforge.data.ingestion.IngestionCoordinator
import com.abhinavxt.novelforge.data.ingestion.SiteProfileValidator
import com.abhinavxt.novelforge.data.source.NovelUrlResolver
import com.abhinavxt.novelforge.ui.viewmodel.BrowserViewModel
import com.google.gson.JsonParser

/**
 * In-App WebView Browser (M3).
 * Supports full cookie/session persistence, manual login/CAPTCHA solving,
 * AI DOM analysis into a [SiteProfile], and one-tap novel import.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    initialUrl: String,
    coordinator: IngestionCoordinator,
    analyzer: AiSiteAnalyzer,
    validator: SiteProfileValidator,
    repository: NovelRepository,
    onBackClick: () -> Unit,
    onOpenNovel: (novelId: String, novelUrl: String, targetChapterUrl: String?) -> Unit,
    viewModel: BrowserViewModel = viewModel(
        factory = BrowserViewModel.Factory(coordinator, analyzer, validator, repository)
    )
) {
    val activeProfile by viewModel.activeProfile.collectAsState()
    val actionState by viewModel.actionState.collectAsState()

    var addressText by remember(initialUrl) {
        mutableStateOf(NovelUrlResolver.normalize(initialUrl) ?: initialUrl.ifBlank { "https://" })
    }
    var loadProgress by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun captureDom(onCaptured: (url: String, html: String) -> Unit) {
        val wv = webViewRef ?: return
        val current = wv.url ?: addressText
        wv.evaluateJavascript("document.documentElement.outerHTML") { raw ->
            val decoded = runCatching {
                JsonParser.parseString(raw).asString
            }.getOrDefault("")
            onCaptured(current, decoded)
        }
    }

    LaunchedEffect(actionState) {
        val imported = actionState as? BrowserViewModel.ActionState.Imported ?: return@LaunchedEffect
        onOpenNovel(imported.novelId, imported.canonicalUrl, imported.targetChapterUrl)
        viewModel.dismissActionState()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    OutlinedTextField(
                        value = addressText,
                        onValueChange = { addressText = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Nhập địa chỉ trang web…") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(
                            onGo = {
                                val normalized = NovelUrlResolver.normalize(addressText) ?: addressText
                                addressText = normalized
                                webViewRef?.loadUrl(normalized)
                            }
                        )
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Đóng trình duyệt")
                    }
                },
                actions = {
                    IconButton(onClick = { webViewRef?.reload() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Tải lại")
                    }
                }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { if (webViewRef?.canGoBack() == true) webViewRef?.goBack() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại")
                            }
                            IconButton(onClick = { if (webViewRef?.canGoForward() == true) webViewRef?.goForward() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Tiến tới")
                            }
                        }
                        AssistChip(
                            onClick = {},
                            label = {
                                Text(
                                    text = activeProfile?.let { "Hồ sơ: ${it.domain} (v${it.profileVersion})" }
                                        ?: "Chưa có Hồ sơ trang",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val compactPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                        OutlinedButton(
                            onClick = {
                                captureDom { url, html ->
                                    viewModel.analyzeCurrentPage(url, html, isChapterPage = false)
                                }
                            },
                            contentPadding = compactPadding,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("AI Truyện", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            onClick = {
                                captureDom { url, html ->
                                    viewModel.analyzeCurrentPage(url, html, isChapterPage = true)
                                }
                            },
                            contentPadding = compactPadding,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("AI Chương", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                        }
                        Button(
                            onClick = {
                                captureDom { url, html ->
                                    viewModel.importCurrentPage(url, html)
                                }
                            },
                            contentPadding = compactPadding,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Nhập", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            if (loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    modifier = Modifier.fillMaxWidth().height(2.dp)
                )
            }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        @SuppressLint("SetJavaScriptEnabled")
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                CookieManager.getInstance().flush()
                                if (!url.isNullOrBlank()) {
                                    addressText = url
                                    viewModel.onPageUrlChanged(url)
                                }
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress
                            }
                        }
                        webViewRef = this
                        if (addressText.startsWith("http")) {
                            loadUrl(addressText)
                        }
                    }
                }
            )
        }
    }

    when (val s = actionState) {
        is BrowserViewModel.ActionState.Working -> {
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Đang xử lý") },
                text = { Text(s.message) },
                confirmButton = {}
            )
        }
        is BrowserViewModel.ActionState.DraftReady -> {
            AlertDialog(
                onDismissRequest = { viewModel.dismissActionState() },
                title = { Text("Xem trước Hồ sơ trang (${s.draft.domain})") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(s.summary)
                        if (s.issues.isNotEmpty()) {
                            Text(
                                text = "Cảnh báo:\n• " + s.issues.joinToString("\n• "),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = { viewModel.confirmSaveDraft(s.draft) }) {
                        Text("Lưu hồ sơ")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.dismissActionState() }) {
                        Text("Hủy")
                    }
                }
            )
        }
        is BrowserViewModel.ActionState.Message -> {
            AlertDialog(
                onDismissRequest = { viewModel.dismissActionState() },
                title = { Text(if (s.isError) "Thông báo" else "Hoàn tất") },
                text = { Text(s.text) },
                confirmButton = {
                    TextButton(onClick = { viewModel.dismissActionState() }) {
                        Text("OK")
                    }
                }
            )
        }
        else -> Unit
    }
}
