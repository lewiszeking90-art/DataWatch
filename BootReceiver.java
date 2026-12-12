package com.datawatch.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.VpnService;

public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String a = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)
                || "android.intent.action.QUICKBOOT_POWERON".equals(a)) {
            SharedPreferences sp = ctx.getSharedPreferences("dw", Context.MODE_PRIVATE);
            if (sp.getBoolean("enabled", true) && Stats.hasAccess(ctx)) {
                try {
                    ctx.startForegroundService(new Intent(ctx, MonitorService.class));
                } catch (Exception ignored) {
                }
            }
            if (sp.getBoolean("fw_enabled", false)) {
                try {
                    if (VpnService.prepare(ctx) == null) {
                        ctx.startService(new Intent(ctx, FirewallService.class));
                    }
                } catch (Exception ignored) {
                }
            }
        }
    }
}
