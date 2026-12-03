package ai.chalkesahil.cliphub

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/** Share-sheet target and text-selection action: the manual fallback for capture. */
class ShareReceiverActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HubRuntime.init(this)
        val text = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else -> null
        }
        if (text.isNullOrEmpty()) {
            Toast.makeText(this, "Nothing to send", Toast.LENGTH_SHORT).show()
        } else {
            HubRuntime.captureLocal(text)
            val note = if (HubRuntime.server == null) "Saved (hub is stopped)" else "Sent to hub"
            Toast.makeText(this, note, Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
