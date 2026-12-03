package ai.chalkesahil.cliphub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (HubRuntime.runOnBoot(ctx)) HubService.start(ctx)
    }
}
