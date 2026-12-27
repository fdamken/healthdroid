package net.damken.fabian.healthdroid

import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import java.text.DateFormat
import java.util.Date

class MainActivity : AppCompatActivity() {
    private lateinit var content: LinearLayout
    private var refreshing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(32))
        }
        scroll.addView(content)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        render()
        refresh()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun label(text: String, size: Float = 16f): TextView = MaterialTextView(this).apply {
        this.text = text
        textSize = size
        setPadding(0, dp(6), 0, dp(6))
    }

    private fun button(text: String, action: () -> Unit): Button = MaterialButton(this).apply {
        this.text = text
        setOnClickListener { action() }
    }

    private fun render() {
        content.removeAllViews()
        content.addView(label("HealthDroid", 28f))
        content.addView(label("Checks from all configured projects", 14f))
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button("Add server") { editServer(null) })
        actions.addView(button(if (refreshing) "Refreshing…" else "Refresh") { refresh() }.apply {
            isEnabled = !refreshing
        })
        content.addView(actions)
        val (updated, results) = HealthData.results(this)
        if (updated != 0L) {
            content.addView(label("Last refresh: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(updated))}", 12f))
        }
        if (results.isEmpty()) {
            content.addView(label("Add a Healthchecks server and a project’s read-only API key. Then add the HealthDroid widget from your home screen.", 16f))
        }
        results.forEachIndexed { index, result ->
            val card = MaterialCardView(this).apply {
                radius = dp(16).toFloat()
            }
            val cardContent = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(12))
            }
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(label(result.server.name, 20f).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f))
            fun moveButton(symbol: String, description: String, delta: Int, enabled: Boolean): Button =
                button(symbol) {
                    HealthData.moveServer(this, result.server.id, delta)
                    ChecksWidget.renderAll(this)
                    render()
                }.apply {
                    contentDescription = description
                    isEnabled = enabled
                    minWidth = 0
                    minimumWidth = 0
                    setPadding(0, 0, 0, 0)
                    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                }
            header.addView(moveButton("↑", "Move ${result.server.name} up", -1, index > 0))
            header.addView(moveButton("↓", "Move ${result.server.name} down", 1, index < results.lastIndex))
            cardContent.addView(header)
            cardContent.addView(label(result.server.url, 12f))
            if (result.error != null) {
                cardContent.addView(label("Error: ${result.error}", 14f).apply {
                    setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorError))
                })
            }
            cardContent.addView(button("Edit server") { editServer(result.server) })
            card.addView(cardContent)
            content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
    }

    private fun refresh(force: Boolean = false) {
        if ((!force && refreshing) || HealthData.servers(this).isEmpty()) return
        refreshing = true
        render()
        HealthData.refresh(this) {
            runOnUiThread {
                refreshing = false
                if (!isFinishing && !isDestroyed) render()
            }
        }
    }

    private fun editServer(server: Server?) {
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), 0, dp(24), 0)
        }
        fun field(hintText: String, value: String, input: Int): EditText {
            val layout = TextInputLayout(this).apply {
                hint = hintText
            }
            val edit = TextInputEditText(this).apply {
                inputType = input
                setText(value)
                setSingleLine()
            }
            layout.addView(edit)
            fields.addView(layout, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            return edit
        }
        val name = field("Name", server?.name ?: "", InputType.TYPE_CLASS_TEXT)
        val url = field("HTTPS server URL", server?.url ?: "https://healthchecks.io",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val key = field("Read-only API key", server?.key ?: "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(if (server == null) "Add server" else "Edit server")
            .setView(fields)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
        if (server != null) {
            builder.setNeutralButton("Remove") { _, _ ->
                MaterialAlertDialogBuilder(this).setMessage("Remove ${server.name}?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Remove") { _, _ ->
                        HealthData.removeServer(this, server.id)
                        ChecksWidget.renderAll(this)
                        render()
                    }.show()
            }
        }
        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val serverName = name.text.toString().trim()
                val apiKey = key.text.toString().trim()
                if (serverName.isEmpty()) {
                    name.error = "Enter a name"
                    return@setOnClickListener
                }
                if (apiKey.isEmpty() || apiKey.any { it.code < 33 || it.code > 126 }) {
                    key.error = "Enter a valid read-only API key"
                    return@setOnClickListener
                }
                val serverUrl = try {
                    HealthData.normalizeUrl(url.text.toString())
                } catch (e: IllegalArgumentException) {
                    url.error = "Enter a valid HTTPS server URL"
                    return@setOnClickListener
                } catch (e: java.net.URISyntaxException) {
                    url.error = "Enter a valid HTTPS server URL"
                    return@setOnClickListener
                }
                HealthData.saveServer(this, server?.id, serverName, serverUrl, apiKey)
                ChecksWidget.renderAll(this)
                dialog.dismiss()
                render()
                refresh(force = true)
            }
        }
        dialog.show()
    }
}
