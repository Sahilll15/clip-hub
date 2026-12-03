package ai.chalkesahil.cliphub

import android.app.Activity
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast

/**
 * A 1x1 invisible window. Android only lets the focused app read the clipboard, so this takes
 * focus, reads once, hands the text to the hub and closes.
 */
class ClipCaptureActivity : Activity() {
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HubRuntime.init(this)
        window.setLayout(1, 1)
        window.setGravity(Gravity.TOP or Gravity.START)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
        noAnimation()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || done) return
        done = true
        val result = capture()
        if (intent.getBooleanExtra(EXTRA_FEEDBACK, false)) Toast.makeText(this, result, Toast.LENGTH_SHORT).show()
        finish()
        noAnimation()
    }

    private fun capture(): String {
        val cm = getSystemService(ClipboardManager::class.java)
        val clip = cm.primaryClip ?: return "Clipboard is empty"
        val desc = clip.description
        if (HubRuntime.isSensitive(desc)) return "Skipped a clip marked sensitive"
        if (HubRuntime.isOwnClip(desc)) return "Already on the hub"
        val text = clip.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrEmpty()) return "Only text clips are supported for now"
        HubRuntime.captureLocal(text)
        return "Sent to hub"
    }

    @Suppress("DEPRECATION")
    private fun noAnimation() {
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        const val EXTRA_FEEDBACK = "feedback"
    }
}
