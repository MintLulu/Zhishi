package com.zhishi.student

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.WindowInsetsController
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.window.OnBackInvokedDispatcher
import org.json.JSONObject
import java.util.concurrent.Executors
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import kotlin.math.max

class MainActivity : Activity() {
    private var webView: WebView? = null
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null

    private val origin = Uri.parse(BuildConfig.STUDENT_WEB_URL).buildUpon()
        .path("").clearQuery().fragment(null).build()
    private val login by lazy { StudentSession(applicationContext, origin.toString()) }
    private var channel: WebMessagePort? = null
    // Future lock policy can observe these transitions without relying on WebView fullscreen.
    private enum class FocusState { IDLE, RUNNING, PAUSED }
    private var focusState = FocusState.IDLE

    private fun disconnectPage() {
        focusState = FocusState.IDLE
        channel?.close()
        channel = null
    }
    private var exitBefore = 0L
    private var exitHint: Toast? = null
    private lateinit var pageContainer: FrameLayout
    private lateinit var offline: View
    private lateinit var retryButton: Button
    private val night: Boolean get() = resources.configuration.isNightModeActive

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Expose the WebView to Chrome DevTools only for debug builds.
        // Release builds keep the production WebView surface closed.
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        window.setDecorFitsSystemWindows(false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        val browser = WebView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString += " ZhishiStudent/${BuildConfig.VERSION_NAME} (AndroidWebView)"
            settings.allowFileAccess = false
            settings.allowContentAccess = true
            // 页面是响应式移动端界面，禁用双指缩放，避免误触放大后界面错位
            overScrollMode = View.OVER_SCROLL_NEVER
            settings.setSupportZoom(false)
            settings.builtInZoomControls = false
            settings.displayZoomControls = false
            // 禁用长按唤起链接网址/文本选择菜单，避免长按导航图标弹出网址
            isLongClickable = false
            setOnLongClickListener { true }
            webViewClient = StudentWebViewClient()
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    view: WebView?,
                    callback: ValueCallback<Array<Uri>>,
                    params: FileChooserParams?,
                ): Boolean {
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = callback
                    return try {
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                        }
                        startActivityForResult(intent, FILE_CHOOSER_REQUEST_CODE)
                        true
                    } catch (_: ActivityNotFoundException) {
                        fileChooserCallback = null
                        callback.onReceiveValue(null)
                        Toast.makeText(this@MainActivity, R.string.file_picker_unavailable, Toast.LENGTH_SHORT).show()
                        false
                    }
                }
            }
        }
        webView = browser

        pageContainer = FrameLayout(this).apply {
            addView(
                browser,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            setOnApplyWindowInsetsListener { _, insets ->
                applySystemBarInsets(browser, insets)
                WindowInsets.CONSUMED
            }
        }
        // 首帧窗口 Insets 尚未下发时也先按状态栏高度留白，避免内容短暂顶进状态栏。
        applySystemBarInsets(browser, null)
        installOfflinePage()
        setContentView(pageContainer)
        pageContainer.post { pageContainer.requestApplyInsets() }

        updateBars(night)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, ::handleBack,
            )
        }
        if (savedInstanceState == null || browser.restoreState(savedInstanceState) == null) {
            browser.loadUrl(BuildConfig.STUDENT_WEB_URL)
        }
    }

    /**
     * 页面始终绘制在系统状态栏/刘海下方：浏览器容器预留顶部内边距，离线页同步避让。
     * 优先使用当前可见的 systemBars/裁切区；状态栏瞬时隐藏或 Insets 尚未回调时回退到
     * 不可见也计算的 statusBars 与系统状态栏高度资源，保证任何时刻都不“顶到”状态栏。
     */
    private fun applySystemBarInsets(browser: WebView, insets: WindowInsets?) {
        val bars = insets?.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val stableTop = insets?.getInsetsIgnoringVisibility(
            WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout(),
        )?.top ?: 0
        val top = max(bars?.top ?: 0, max(stableTop, statusBarHeight()))
        val bottom = insets?.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())?.bottom ?: 0
        val left = bars?.left ?: 0
        val right = bars?.right ?: 0
        (browser.layoutParams as? FrameLayout.LayoutParams)?.let { layoutParams ->
            layoutParams.setMargins(left, top, right, bottom)
            browser.layoutParams = layoutParams
        }
        if (::offline.isInitialized) offline.setPadding(left, top, right, bottom)
    }

    /** 系统状态栏高度资源（dimen 名称由 framework 提供），仅在 Insets 尚未到达时兜底。 */
    private fun statusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else 0
    }

    private fun installOfflinePage() {
        val visible = ::offline.isInitialized && offline.visibility == View.VISIBLE
        val pending = visible && !retryButton.isEnabled
        if (::offline.isInitialized) pageContainer.removeView(offline)
        offline = layoutInflater.inflate(R.layout.offline, pageContainer, false)
        offline.visibility = if (visible) View.VISIBLE else View.GONE
        retryButton = offline.findViewById(R.id.retry)
        setRetryPending(pending)
        retryButton.setOnClickListener {
            setRetryPending(true)
            webView?.loadUrl(BuildConfig.STUDENT_WEB_URL)
        }
        pageContainer.addView(offline)
    }

    private fun setRetryPending(pending: Boolean) {
        retryButton.isEnabled = !pending
        retryButton.setText(if (pending) R.string.reconnecting else R.string.retry)
    }

    private fun updateBars(dark: Boolean) {
        val background = Color.parseColor(if (dark) "#0F1820" else "#F2F2F7")
        window.decorView.setBackgroundColor(background)
        pageContainer.setBackgroundColor(background)
        webView?.setBackgroundColor(background)
        val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (dark) 0 else mask, mask)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        installOfflinePage()
        pageContainer.requestApplyInsets()
        updateBars(night)
        channel?.postMessage(WebMessage(if (night) "dark" else "light"))
    }

    @Deprecated("Back button on Android 12")
    override fun onBackPressed() = handleBack()

    private fun handleBack() {
        val browser = webView ?: return
        val page = browser.url?.let { Uri.parse(it) }
        val studentPage = page != null && isStudentPage(page)
        val previous = browser.copyBackForwardList().run {
            if (currentIndex > 0) getItemAtIndex(currentIndex - 1)?.url else null
        }
        val previousDocument = previous != null && previous.substringBefore('#') != browser.url?.substringBefore('#')
        val dispatch = if (studentPage) "window.zhishiBack?.()" else "null"
        browser.evaluateJavascript(dispatch) { result ->
            if (webView !== browser || isFinishing) return@evaluateJavascript
            when {
                result == "true" -> exitBefore = 0L
                focusState == FocusState.RUNNING -> {
                    exitBefore = 0L
                    Toast.makeText(this, R.string.focus_running, Toast.LENGTH_SHORT).show()
                }
                result != "false" && studentPage && page?.fragment?.contains('?') == true -> {
                    exitBefore = 0L
                    if (browser.canGoBack()) browser.goBack()
                    else browser.evaluateJavascript("location.replace(location.href.split('?')[0])", null)
                }
                (previousDocument || (result != "false" && !studentPage)) && browser.canGoBack() -> {
                    exitBefore = 0L
                    browser.goBack()
                }
                SystemClock.elapsedRealtime() < exitBefore -> {
                    exitHint?.cancel()
                    finish()
                }
                else -> {
                    exitBefore = SystemClock.elapsedRealtime() + 2000L
                    exitHint = Toast.makeText(this, R.string.back_again, Toast.LENGTH_SHORT).also { it.show() }
                }
            }
        }
    }

    @Deprecated("Use Activity Result APIs when available")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == FILE_CHOOSER_REQUEST_CODE) {
            val uri = if (resultCode == RESULT_OK) data?.data else null
            fileChooserCallback?.onReceiveValue(uri?.let { arrayOf(it) })
            fileChooserCallback = null
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView?.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onPause() {
        exitBefore = 0L
        exitHint?.cancel()
        webView?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView?.onResume()
        if (::pageContainer.isInitialized) pageContainer.post { pageContainer.requestApplyInsets() }
    }

    override fun onStop() {
        channel?.postMessage(WebMessage("background"))
        super.onStop()
    }

    override fun onDestroy() {
        disconnectPage()
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        webView?.apply {
            stopLoading()
            webChromeClient = null
            webViewClient = WebViewClient()
            destroy()
        }
        webView = null
        super.onDestroy()
    }

    private fun sameOrigin(uri: Uri) = uri.scheme == origin.scheme &&
        uri.host.equals(origin.host, ignoreCase = true) && uri.port == origin.port

    private fun isStudentPage(uri: Uri): Boolean {
        val start = Uri.parse(BuildConfig.STUDENT_WEB_URL).path.orEmpty().ifEmpty { "/" }
        return sameOrigin(uri) && (uri.path == start || uri.path == start.trimEnd('/') + "/index.html")
    }

    private inner class StudentWebViewClient : WebViewClient() {
        private var failed = false

        private fun showFailure(view: WebView) {
            if (view !== webView) return
            failed = true
            disconnectPage()
            view.visibility = View.INVISIBLE
            updateBars(night)
            setRetryPending(false)
            offline.visibility = View.VISIBLE
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) showFailure(view)
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (request.isForMainFrame) showFailure(view)
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            failed = false
            // Keep the native page above a retry until the student document has loaded.
            view.visibility = View.INVISIBLE
            disconnectPage()
            exitBefore = 0L
            if (!isStudentPage(Uri.parse(url))) {
                view.stopLoading()
                showFailure(view)
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            val page = Uri.parse(url)
            if (failed || channel != null || view !== webView || !isStudentPage(page)) return
            view.visibility = View.VISIBLE
            offline.visibility = View.GONE
            val (host, student) = view.createWebMessageChannel()
            channel = host
            host.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                override fun onMessage(port: WebMessagePort, message: WebMessage) {
                    if (host !== channel) return
                    when (val data = message.data ?: return) {
                        "ready" -> sessionIO.execute {
                            val saved = login.read()
                            runOnUiThread {
                                if (host === channel) {
                                    val reply = JSONObject().put("night", night).put("session", saved)
                                    host.postMessage(WebMessage(reply.toString()))
                                }
                            }
                        }
                        "dark", "light" -> updateBars(data == "dark")
                        "focus:running" -> focusState = FocusState.RUNNING
                        "focus:paused" -> focusState = FocusState.PAUSED
                        "focus:idle" -> focusState = FocusState.IDLE
                        "clear" -> sessionIO.execute { login.save(null) }
                        "navigated" -> { exitBefore = 0L; exitHint?.cancel() }
                        else -> if (data.startsWith("save:") && data.length <= 16384) {
                            sessionIO.execute { login.save(data.substring(5)) }
                        }
                    }
                }
            })
            view.postWebMessage(WebMessage("zhishi:student:v1", arrayOf(student)), origin)
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame) return request.url.pathSegments.firstOrNull() == "admin"
            return routeNavigation(request.url)
        }

        @Suppress("DEPRECATION")
        override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
            return routeNavigation(Uri.parse(url))
        }

        private fun routeNavigation(uri: Uri): Boolean {
            if (isStudentPage(uri)) return false
            if (uri.pathSegments.firstOrNull().equals("admin", ignoreCase = true)) return true
            return openExternal(uri)
        }

        private fun openExternal(uri: Uri): Boolean {
            return try {
                startActivity(Intent(Intent.ACTION_VIEW, uri))
                true
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this@MainActivity, R.string.link_cannot_be_opened, Toast.LENGTH_SHORT).show()
                true
            }
        }
    }

    private companion object {
        val sessionIO = Executors.newSingleThreadExecutor()
        const val FILE_CHOOSER_REQUEST_CODE = 1001
    }
}
