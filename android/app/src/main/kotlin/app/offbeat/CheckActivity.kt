package app.offbeat

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.widget.Toast

/** Reads what the buds support and shows the raw answers, ready to send to whoever works on the app. */
class CheckActivity : Activity(), Hub.Listener {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Hub.init(this)
        val kit = Kit(this, Look.of(Hub.prefs(this).getString("look", null)))
        val root = kit.column().apply { setPadding(kit.dp(16), kit.dp(12), kit.dp(16), kit.dp(24)) }
        root.addView(kit.text(getString(R.string.check_title), 26f, bold = true), kit.wide())
        root.addView(kit.text(getString(R.string.check_sub), 14f, kit.look.dim), kit.wide(top = 2))
        val out = kit.text(getString(R.string.check_running), 12f).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            background = kit.round(kit.look.well, 16)
            setPadding(kit.dp(14), kit.dp(14), kit.dp(14), kit.dp(14))
        }
        val buttons = kit.row()
        root.addView(buttons, kit.wide(top = 16))
        root.addView(out, kit.wide(top = 14))
        setContentView(frame(kit, root))
        Hub.report { text ->
            if (isDestroyed) return@report
            out.text = text ?: getString(R.string.check_failed)
            if (text == null) return@report
            buttons.addView(kit.button(getString(R.string.copy), true) {
                getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Offbeat", text))
                Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
            }, kit.share())
            buttons.addView(kit.button(getString(R.string.share)) {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
            }, kit.share(start = 10))
        }
    }

    override fun onStart() { super.onStart(); Hub.add(this) }
    override fun onStop() { Hub.remove(this); super.onStop() }
    override fun onUi(ui: Ui) {}
}
