package com.amrish.jarvis.memory

import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

class MemoryActivity : AppCompatActivity() {
    private lateinit var store: MemoryStore
    private lateinit var category: EditText
    private lateinit var content: EditText
    private lateinit var list: LinearLayout
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = MemoryStore(this)
        title = "Jarvis Memory"
        category = EditText(this).apply { hint = "Category (e.g. preference)" }
        content = EditText(this).apply { hint = "Memory to save (never enter passwords, OTPs or API keys)"; minLines = 3 }
        status = TextView(this).apply { text = "Memory is stored locally and encrypted." }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val save = Button(this).apply {
            text = "SAVE ENCRYPTED MEMORY"
            setOnClickListener {
                val ok = store.remember(category.text.toString(), content.text.toString())
                status.text = if (ok) "Saved locally." else "Not saved. Empty or sensitive-looking content was rejected."
                if (ok) { content.text.clear(); refresh() }
            }
        }
        val clear = Button(this).apply {
            text = "DELETE ALL MEMORY"
            setOnClickListener {
                AlertDialog.Builder(this@MemoryActivity)
                    .setTitle("Delete all local memory?")
                    .setMessage("This cannot be undone.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete") { _, _ -> store.clear(); refresh(); status.text = "All local memory deleted." }
                    .show()
            }
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            addView(status)
            addView(category, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(content, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(save)
            addView(clear)
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(layout)
        refresh()
    }

    private fun refresh() {
        list.removeAllViews()
        store.recent(50).forEach { item ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 12, 0, 12) }
            row.addView(TextView(this).apply { text = "${item.category} • ${item.content}" })
            row.addView(Button(this).apply {
                text = "Delete"
                setOnClickListener { store.delete(item.id); refresh() }
            })
            list.addView(row)
        }
    }
}
