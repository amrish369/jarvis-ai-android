package com.amrish.jarvis.browser

import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class BrowserActivity : AppCompatActivity() {
    private lateinit var agent: BrowserAgent
    private lateinit var address: EditText
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Jarvis Secure Browser"
        status = TextView(this).apply { text = "Browser ready. HTTPS only; financial destinations blocked." }
        address = EditText(this).apply {
            hint = "https://example.com"
            setSingleLine(true)
        }
        agent = BrowserAgent(this, { message -> runOnUiThread { status.text = message } },
            { summary -> runOnUiThread { status.text = "Page loaded (${summary.length} characters). Review before any action." } })

        val open = Button(this).apply {
            text = "Open"
            setOnClickListener {
                val raw = address.text.toString().trim()
                val url = if (raw.startsWith("https://", true)) raw else "https://$raw"
                agent.navigate(url)
            }
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(address, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(open)
            addView(status)
            addView(agent.webView, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(layout)
        intent.getStringExtra(EXTRA_URL)?.let { address.setText(it); agent.navigate(it) }
    }

    override fun onDestroy() {
        agent.destroy()
        super.onDestroy()
    }

    companion object { const val EXTRA_URL = "browser_url" }
}
