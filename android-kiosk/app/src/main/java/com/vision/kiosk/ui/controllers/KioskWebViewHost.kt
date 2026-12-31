package com.vision.kiosk.ui.controllers

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.vision.kiosk.R
import com.vision.kiosk.data.AppShortcutsRegistry
import com.vision.kiosk.ui.ThemeRes

/**
 * Uygulamalar ve AI (Hermes) sekmeleri için ortak gömülü WebView yaşam döngüsü yöneticisi.
 * Ortak güvenlik bayraklarını, hata katmanını, gece modu stil enjeksiyonunu,
 * yeniden yükleme yedeklemesini ve beş adımlı bellek temizliğini tek yerde toplar.
 */
internal class KioskWebViewHost(
    private val context: Context,
    private val container: FrameLayout,
    private val progressBar: ProgressBar,
    private val backButton: View,
    private val errorOverlay: View,
    private val errorDetail: TextView,
    private val mediaPlaybackRequiresUserGesture: Boolean = true,
    private val enableThirdPartyCookies: Boolean = false,
    private val darkBackgroundHex: String,
    private val isDarkModeEnabled: () -> Boolean,
    private val formatErrorDetail: (String) -> String = { it },
    private val onPageUrlChanged: ((String) -> Unit)? = null,
    private val onTitleChanged: ((String) -> Unit)? = null,
    private val onShowCustomView: ((View?, WebChromeClient.CustomViewCallback?) -> Unit)? = null,
    private val onHideCustomView: (() -> Unit)? = null
) {
    private var webView: WebView? = null

    var loadedUrl: String = ""
        private set

    val isAttached: Boolean
        get() = webView != null

    /** Yeni bir WebView oluşturur, kapsayıcıya ekler ve [url] adresini yükler. */
    @SuppressLint("SetJavaScriptEnabled")
    fun open(url: String) {
        if (webView != null) {
            destroy()
        }
        hideError()
        loadedUrl = url

        val wv = WebView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(ThemeRes.color(context, R.attr.visionBackground))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = this@KioskWebViewHost.mediaPlaybackRequiresUserGesture
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                loadWithOverviewMode = true
                useWideViewPort = true
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val target = request?.url?.toString().orEmpty()
                    return !AppShortcutsRegistry.isAllowedUrl(target)
                }

                override fun onPageFinished(view: WebView?, pageUrl: String?) {
                    onPageUrlChanged?.invoke(pageUrl.orEmpty())
                    backButton.alpha = backButtonAlpha(view?.canGoBack() == true)
                    if (view != null) {
                        injectColorSchemeHint(view)
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        showError(error?.description?.toString().orEmpty())
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?
                ) {
                    if (request?.isForMainFrame == true) {
                        val code = errorResponse?.statusCode ?: return
                        if (isServerHttpError(code)) {
                            showError("HTTP $code")
                        }
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) {
                        onTitleChanged?.invoke(title)
                    }
                }

                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (isProgressVisible(newProgress)) {
                        progressBar.visibility = View.VISIBLE
                        progressBar.progress = newProgress
                    } else {
                        progressBar.visibility = View.GONE
                    }
                }

                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    val handler = onShowCustomView
                    if (handler != null) {
                        handler(view, callback)
                    } else {
                        super.onShowCustomView(view, callback)
                    }
                }

                override fun onHideCustomView() {
                    val handler = onHideCustomView
                    if (handler != null) {
                        handler()
                    } else {
                        super.onHideCustomView()
                    }
                }
            }
        }

        if (enableThirdPartyCookies) {
            try {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(wv, true)
            } catch (_: Throwable) {
            }
        }

        webView = wv
        backButton.alpha = BACK_DISABLED_ALPHA
        progressBar.progress = 0
        progressBar.visibility = View.VISIBLE
        container.removeAllViews()
        container.addView(wv)
        wv.loadUrl(url)
    }

    /**
     * Etkin WebView varsa ve hedef adres değişmişse yeni adresi yükler;
     * WebView henüz yoksa oluşturup [url] adresini açar.
     */
    fun ensureLoaded(url: String) {
        val existing = webView
        if (existing != null) {
            if (loadedUrl != url) {
                hideError()
                loadedUrl = url
                existing.loadUrl(url)
            }
            return
        }
        open(url)
    }

    fun reload(targetUrl: String = loadedUrl) {
        val wv = webView ?: return
        hideError()
        if (shouldLoadFallbackUrl(wv.url, loadedUrl, targetUrl)) {
            if (AppShortcutsRegistry.isAllowedUrl(targetUrl)) {
                loadedUrl = targetUrl
                wv.loadUrl(targetUrl)
            }
        } else {
            wv.reload()
        }
    }

    fun goBackIfPossible(): Boolean {
        val wv = webView ?: return false
        if (!wv.canGoBack()) return false
        hideError()
        wv.goBack()
        return true
    }

    fun showError(detail: String) {
        progressBar.visibility = View.GONE
        if (detail.isNotBlank()) {
            errorDetail.text = formatErrorDetail(detail)
            errorDetail.visibility = View.VISIBLE
        } else {
            errorDetail.visibility = View.GONE
        }
        errorOverlay.visibility = View.VISIBLE
    }

    fun hideError() {
        errorOverlay.visibility = View.GONE
        errorDetail.text = ""
    }

    fun applyColorSchemeHint() {
        val wv = webView ?: return
        injectColorSchemeHint(wv)
    }

    private fun injectColorSchemeHint(wv: WebView) {
        val js = buildColorSchemeScript(
            darkEnabled = isDarkModeEnabled(),
            darkBackgroundHex = darkBackgroundHex
        )
        try {
            wv.evaluateJavascript(js, null)
        } catch (_: Throwable) {
        }
    }

    /**
     * WebView'i bellekten ve CPU'dan kesin olarak temizler:
     * `stopLoading` -> `loadUrl("about:blank")` -> `clearHistory` -> `removeAllViews` -> `destroy`.
     */
    fun destroy() {
        hideError()
        loadedUrl = ""
        val wv = webView
        webView = null
        if (wv != null) {
            try {
                wv.stopLoading()
                wv.loadUrl(ABOUT_BLANK)
                wv.clearHistory()
            } catch (_: Throwable) {
            }
            container.removeAllViews()
            try {
                wv.destroy()
            } catch (_: Throwable) {
            }
        } else {
            container.removeAllViews()
        }
        progressBar.visibility = View.GONE
    }

    companion object {
        internal const val BACK_ENABLED_ALPHA = 1.0f
        internal const val BACK_DISABLED_ALPHA = 0.45f
        internal const val MIN_HTTP_ERROR_STATUS = 500
        internal const val ABOUT_BLANK = "about:blank"

        internal fun buildColorSchemeScript(
            darkEnabled: Boolean,
            darkBackgroundHex: String
        ): String = if (darkEnabled) {
            "(function(){try{var d=document.documentElement;d.style.colorScheme='dark';if(!document.getElementById('__vision_night')){var s=document.createElement('style');s.id='__vision_night';s.textContent='html,body{background:$darkBackgroundHex!important;color-scheme:dark!important;}';document.head.appendChild(s);}}catch(e){}})();"
        } else {
            "(function(){try{var s=document.getElementById('__vision_night');if(s)s.remove();document.documentElement.style.colorScheme='';}catch(e){}})();"
        }

        internal fun backButtonAlpha(canGoBack: Boolean): Float =
            if (canGoBack) BACK_ENABLED_ALPHA else BACK_DISABLED_ALPHA

        internal fun isProgressVisible(progress: Int): Boolean = progress in 1..99

        internal fun isServerHttpError(statusCode: Int): Boolean =
            statusCode >= MIN_HTTP_ERROR_STATUS

        internal fun shouldLoadFallbackUrl(
            currentUrl: String?,
            loadedUrl: String,
            targetUrl: String
        ): Boolean =
            currentUrl.isNullOrBlank() || currentUrl == ABOUT_BLANK || loadedUrl != targetUrl
    }
}
