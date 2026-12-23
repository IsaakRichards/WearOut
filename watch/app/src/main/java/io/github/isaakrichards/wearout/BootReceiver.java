package io.github.isaakrichards.wearout;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!BridgeService.isEnabled(context)) return;
        BridgeLog.add(context, "Starting after " + intent.getAction());
        BridgeService.start(context);
    }
}
