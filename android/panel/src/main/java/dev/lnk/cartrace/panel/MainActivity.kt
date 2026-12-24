package dev.lnk.cartrace.panel

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback

class MainActivity : ComponentActivity() {
    private lateinit var webView: WebView
    private lateinit var phone: PhoneBridge

    private var errorPending = false
    private var showingOffline = false
    private var clearHistoryOnLoad = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        phone = PhoneBridge(this)
        webView = WebView(this).apply {
            setBackgroundColor(getColor(R.color.panel_bg))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            // The page offers native sharing only when it sees this.
            settings.userAgentString += " CarTracePanel/${BuildConfig.VERSION_NAME}"
            webViewClient = PanelClient()
        }
        setContentView(webView)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!showingOffline && webView.canGoBack()) {
                    webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        val restored = savedInstanceState?.let { webView.restoreState(it) }
        if (restored == null) webView.loadUrl(BuildConfig.PANEL_URL)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        phone.resume()
    }

    override fun onPause() {
        phone.pause()
        super.onPause()
    }

    override fun onDestroy() {
        phone.disconnect()
        webView.destroy()
        super.onDestroy()
    }

    private fun retry() {
        showingOffline = false
        clearHistoryOnLoad = true
        webView.loadUrl(BuildConfig.PANEL_URL)
    }

    private fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, null))
    }

    private inner class PanelClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            if (PanelLinks.isRetry(url)) {
                retry()
                return true
            }
            PanelLinks.shareText(url)?.let {
                share(it)
                return true
            }
            if (PanelLinks.isInternal(url, BuildConfig.PANEL_URL)) return false
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: ActivityNotFoundException) {
                // No app can handle it; ignore.
            }
            return true
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            phone.disconnect()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            errorPending = true
            showingOffline = true
            view.loadDataWithBaseURL(null, OfflinePage.html(), "text/html", "utf-8", null)
        }

        override fun onPageFinished(view: WebView, url: String?) {
            if (!errorPending && url != null && PanelLinks.isInternal(url, BuildConfig.PANEL_URL)) {
                phone.connect(view, BuildConfig.PANEL_URL)
            }
            when {
                url == "about:blank" -> {
                    showingOffline = true
                    errorPending = false
                }
                !errorPending && !showingOffline && clearHistoryOnLoad -> {
                    clearHistoryOnLoad = false
                    view.clearHistory()
                }
            }
        }
    }
}
