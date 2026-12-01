package com.amrish.jarvis.browser

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.amrish.jarvis.security.ActionPolicy

class BrowserAgent(
    context: Context,
    private val onBlocked: (String) -> Unit,
    private val onPageSummary: (String) -> Unit
) {
    @SuppressLint("SetJavaScriptEnabled")
    val webView: WebView = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        webChromeClient = WebChromeClient()
        addJavascriptInterface(PageBridge(onPageSummary), "JarvisPage")
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (!ActionPolicy.isSafeHttpsUrl(url)) {
                    onBlocked("Blocked unsafe or financial destination")
                    return true
                }
                return false
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (!ActionPolicy.isSafeHttpsUrl(url)) {
                    onBlocked("Automation is disabled on this destination")
                    return
                }
                view.evaluateJavascript(
                    "(function(){var t=(document.body&&document.body.innerText)||'';JarvisPage.report(t.slice(0,12000));})();",
                    null
                )
            }
        }
    }

    fun navigate(url: String): Boolean {
        if (!ActionPolicy.isSafeHttpsUrl(url)) {
            onBlocked("Only HTTPS non-financial destinations are allowed")
            return false
        }
        webView.loadUrl(url)
        return true
    }

    /** Call only after a visible user confirmation. Exact text match; no arbitrary JS input. */
    fun clickVisibleTextAfterApproval(text: String) {
        val safe = JSONObjectEscaper.quote(text.take(160))
        webView.evaluateJavascript(
            "(function(){var n=[...document.querySelectorAll('a,button,[role=button]')].find(e=>(e.innerText||'').trim()===$safe);if(n){n.click();return 'clicked';}return 'not_found';})()",
            null
        )
    }

    /** Call only after a visible user confirmation. Never use for passwords or payment data. */
    fun fillFirstTextFieldAfterApproval(value: String) {
        val safe = JSONObjectEscaper.quote(value.take(1000))
        webView.evaluateJavascript(
            "(function(){var e=[...document.querySelectorAll('input:not([type=password]):not([type=hidden]),textarea')].find(x=>!x.disabled);if(!e)return 'not_found';e.focus();e.value=$safe;e.dispatchEvent(new Event('input',{bubbles:true}));return 'filled';})()",
            null
        )
    }

    fun destroy() {
        webView.removeJavascriptInterface("JarvisPage")
        webView.stopLoading()
        webView.destroy()
    }

    private class PageBridge(private val callback: (String) -> Unit) {
        @JavascriptInterface fun report(text: String) {
            callback(text.take(12000))
        }
    }
}

/** Minimal JSON string quoting for values interpolated into a fixed JS expression. */
private object JSONObjectEscaper {
    fun quote(value: String): String = org.json.JSONObject.quote(value)
}
