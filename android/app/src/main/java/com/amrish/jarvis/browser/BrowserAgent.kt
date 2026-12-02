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
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                if (!ActionPolicy.isSafeHttpsUrl(request.url.toString())) {
                    onBlocked("Blocked unsafe or financial destination")
                    return true
                }
                return false
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (!ActionPolicy.isSafeHttpsUrl(url)) {
                    onBlocked("Automation disabled on this destination")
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
            onBlocked("Only HTTPS non-financial websites are allowed")
            return false
        }
        webView.loadUrl(url)
        return true
    }

    fun search(query: String): Boolean {
        val q = query.trim().take(300)
        if (q.isBlank()) return false
        return navigate(
            "https://www.google.com/search?q=" + android.net.Uri.encode(q)
        )
    }

    fun readPage() {
        webView.evaluateJavascript(
            "(function(){var t=(document.body&&document.body.innerText)||'No readable page text';JarvisPage.report(t.slice(0,12000));})();",
            null
        )
    }

    fun clickVisibleTextAfterApproval(text: String) {
        val safe = org.json.JSONObject.quote(text.take(160))
        webView.evaluateJavascript(
            "(function(){var n=[...document.querySelectorAll('a,button,[role=button]')].find(e=>(e.innerText||e.getAttribute('aria-label')||'').trim()===$safe);if(n){n.click();return 'clicked'}return 'not_found'})()",
            null
        )
    }

    fun scroll(down: Boolean) {
        webView.evaluateJavascript(
            if (down)
                "window.scrollBy({top:Math.max(400,window.innerHeight*.75),behavior:'smooth'});"
            else
                "window.scrollBy({top:-Math.max(400,window.innerHeight*.75),behavior:'smooth'});",
            null
        )
    }

    fun goBack(): Boolean {
        if (!webView.canGoBack()) return false
        webView.goBack()
        return true
    }

    fun destroy() {
        webView.removeJavascriptInterface("JarvisPage")
        webView.stopLoading()
        webView.destroy()
    }

    private class PageBridge(private val callback: (String) -> Unit) {
        @JavascriptInterface
        fun report(text: String) {
            callback(text.take(12000))
        }
    }
}
