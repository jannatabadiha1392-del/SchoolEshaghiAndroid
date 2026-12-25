
package ir.school.eshaghi

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebView.WebViewTransport
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.firebase.messaging.FirebaseMessaging
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var root: FrameLayout
    private lateinit var webView: WebView
    private var popupWebView: WebView? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingWebPermission: PermissionRequest? = null

    private val filePicker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->

            val callback = fileCallback
            fileCallback = null
            if (callback == null) return@registerForActivityResult

            val data = result.data

            val uris = if (result.resultCode == RESULT_OK && data != null) {
                val clip = data.clipData

                when {
                    clip != null -> Array(clip.itemCount) { i ->
                        clip.getItemAt(i).uri
                    }
                    data.data != null -> arrayOf(data.data!!)
                    else -> emptyArray()
                }
            } else {
                emptyArray()
            }

            callback.onReceiveValue(uris)
        }

    private val cameraPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->

            val request = pendingWebPermission
            pendingWebPermission = null

            if (granted && request != null) {
                request.grant(request.resources)
            } else {
                request?.deny()
            }
        }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                Toast.makeText(
                    this,
                    "برای دریافت اعلان‌ها باید اجازه نمایش اعلان را بدهید.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        root = FrameLayout(this)
        webView = WebView(this)

        root.addView(webView, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)

        // دریافت شناسه اختصاصی Firebase گوشی
        FirebaseMessaging.getInstance().token
            .addOnSuccessListener { token ->
                getSharedPreferences("school_firebase", MODE_PRIVATE)
                    .edit()
                    .putString("fcm_token", token)
                    .apply()

                runOnUiThread {
                    if (::webView.isInitialized) {
                        injectFcmToken(webView)
                    }
                }
            }
            .addOnFailureListener {
                Toast.makeText(
                    this,
                    "دریافت شناسه اعلان ناموفق بود",
                    Toast.LENGTH_LONG
                ).show()
            }

        // درخواست اجازه نمایش اعلان در اندروید ۱۳ به بالا
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }

        configureWebView(webView, isMain = true)
        installFcmBridge(webView)

        if (savedInstanceState == null) {
            webView.loadUrl(SCHOOL_WEB_APP_URL)
        } else {
            webView.restoreState(savedInstanceState)
        }
    }
private fun installFcmBridge(target: WebView) {

    if (!WebViewFeature.isFeatureSupported(
            WebViewFeature.WEB_MESSAGE_LISTENER
        )
    ) {
        Toast.makeText(
            this,
            "قابلیت ارتباط با صفحه وب در WebView پشتیبانی نمی‌شود.",
            Toast.LENGTH_LONG
        ).show()
        return
    }

    WebViewCompat.addWebMessageListener(
        target,
        "SchoolAndroid",
        setOf(
            "https://script.google.com",
            "https://script.googleusercontent.com",
            "https://*.googleusercontent.com"
        ),
        object : WebViewCompat.WebMessageListener {

            override fun onPostMessage(
                view: WebView,
                message: WebMessageCompat,
                sourceOrigin: Uri,
                isMainFrame: Boolean,
                replyProxy: JavaScriptReplyProxy
            ) {

                val host = sourceOrigin.host.orEmpty()

                val allowed =
                    sourceOrigin.scheme == "https" &&
                    (
                        host == "script.google.com" ||
                        host == "script.googleusercontent.com" ||
                        host.endsWith(".googleusercontent.com")
                    )

                if (!allowed) return

                if (message.data != "GET_FCM_TOKEN") return

                val token = getSharedPreferences(
                    "school_firebase",
                    MODE_PRIVATE
                ).getString("fcm_token", "").orEmpty()

                val response = if (token.isBlank()) {
                    JSONObject()
                        .put("type", "FCM_TOKEN")
                        .put("error", "TOKEN_NOT_READY")
                } else {
                    JSONObject()
                        .put("type", "FCM_TOKEN")
                        .put("token", token)
                }

                replyProxy.postMessage(response.toString())
            }
        }
    )
}
    // قرار دادن شناسه Firebase در صفحه اصلی سامانه
    private fun injectFcmToken(target: WebView) {
    val host = Uri.parse(target.url.orEmpty()).host.orEmpty()

    if (
        host != "script.google.com" &&
        host != "script.googleusercontent.com"
    ) {
        Toast.makeText(
            this,
            "دامنه صفحه مجاز نیست: $host",
            Toast.LENGTH_LONG
        ).show()
        return
    }

    val token = getSharedPreferences("school_firebase", MODE_PRIVATE)
        .getString("fcm_token", "")
        .orEmpty()

    if (token.isBlank()) {
        Toast.makeText(
            this,
            "شناسه Firebase در گوشی ذخیره نشده است.",
            Toast.LENGTH_LONG
        ).show()
        return
    }

    val script = """
        window.__SCHOOL_FCM_TOKEN = ${JSONObject.quote(token)};
        console.log("FCM token injected");
    """.trimIndent()

    target.evaluateJavascript(script) { result ->
        Toast.makeText(
            this,
            "شناسه Firebase به صفحه ارسال شد.",
            Toast.LENGTH_LONG
        ).show()
    }
}

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(view: WebView, isMain: Boolean) {

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(view, true)
        }

        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadsImagesAutomatically = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            allowFileAccess = true
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = userAgentString.replace("; wv", "")
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            textZoom = 100
        }

        view.webViewClient = object : WebViewClient() {

            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)

                if (view === webView) {
                    injectFcmToken(view)
                }
            }

            override fun shouldOverrideUrlLoading(
                v: WebView,
                request: WebResourceRequest
            ): Boolean {

                val url = request.url
                val host = url.host.orEmpty()

                val internal =
                    host == "script.google.com" ||
                    host == "script.googleusercontent.com" ||
                    host == "accounts.google.com" ||
                    host.endsWith(".google.com") ||
                    host == "google.com" ||
                    host == "jannatabadiha1392-del.github.io"

                if (internal) return false

                if (url.scheme == "http" || url.scheme == "https") {
                    startActivity(Intent(Intent.ACTION_VIEW, url))
                    return true
                }

                return true
            }
        }

        view.webChromeClient = object : WebChromeClient() {

            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {

                fileCallback?.onReceiveValue(null)
                fileCallback = callback

                val intent = params?.createIntent()
                    ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    }

                intent.addCategory(Intent.CATEGORY_OPENABLE)
                intent.type = "*/*"

                return try {
                    filePicker.launch(intent)
                    true
                } catch (_: Exception) {
                    fileCallback = null
                    callback?.onReceiveValue(null)
                    false
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {

                runOnUiThread {
                    val wantsVideo = request.resources.contains(
                        PermissionRequest.RESOURCE_VIDEO_CAPTURE
                    )

                    if (!wantsVideo) {
                        request.deny()
                    } else if (
                        ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.CAMERA
                        ) == PackageManager.PERMISSION_GRANTED
                    ) {
                        request.grant(request.resources)
                    } else {
                        pendingWebPermission = request
                        cameraPermission.launch(Manifest.permission.CAMERA)
                    }
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?
            ): Boolean {

                if (popupWebView != null) return false

                val popup = WebView(this@MainActivity)
                popupWebView = popup

                root.addView(popup, FrameLayout.LayoutParams(-1, -1))

                configureWebView(popup, isMain = false)

                val message = resultMsg ?: return false
                val transport = message.obj as? WebViewTransport ?: return false

                transport.webView = popup
                message.sendToTarget()

                return true
            }

            override fun onCloseWindow(window: WebView?) {
                closePopup()
            }
        }

        view.setDownloadListener(
            DownloadListener { url, userAgent, _, mimeType, _ ->
                try {
                    val request = DownloadManager.Request(Uri.parse(url))
                        .setMimeType(mimeType)
                        .addRequestHeader("User-Agent", userAgent)
                        .addRequestHeader(
                            "Cookie",
                            CookieManager.getInstance().getCookie(url).orEmpty()
                        )
                        .setTitle("دانلود فایل مدرسه")
                        .setDescription("در حال دریافت فایل")
                        .setNotificationVisibility(
                            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                        )
                        .setDestinationInExternalPublicDir(
                            Environment.DIRECTORY_DOWNLOADS,
                            "school_file"
                        )

                    (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager)
                        .enqueue(request)

                    Toast.makeText(
                        this,
                        "دانلود آغاز شد",
                        Toast.LENGTH_SHORT
                    ).show()

                } catch (_: Exception) {
                    Toast.makeText(
                        this,
                        "دانلود انجام نشد",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        )
    }

    private fun closePopup() {
        popupWebView?.let {
            root.removeView(it)
            it.stopLoading()
            it.destroy()
        }

        popupWebView = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Deprecated in Android API but still used for WebView navigation")
    override fun onBackPressed() {

        val popup = popupWebView

        if (popup != null) {
            if (popup.canGoBack()) {
                popup.goBack()
            } else {
                closePopup()
            }
        } else if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        closePopup()

        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.destroy()
        }

        super.onDestroy()
    }

    companion object {
        private const val SCHOOL_WEB_APP_URL =
            "https://script.google.com/macros/s/AKfycbzaO-TE1-6sZ4DW-Ie-JGaZ3n22rtN5TBCBM0G0LfRaBzsANaCbLuyVNzYF-3GwBC3K/exec"
    }
}
