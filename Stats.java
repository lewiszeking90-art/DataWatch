package com.datawatch.app;

import android.app.AppOpsManager;
import android.app.usage.NetworkStats;
import android.app.usage.NetworkStatsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.net.ConnectivityManager;
import android.os.Process;

import java.util.Calendar;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class Stats {

    private static final Map<Integer, String> LABELS = new ConcurrentHashMap<>();

    private Stats() {}

    static boolean hasAccess(Context c) {
        AppOpsManager ops = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
        int mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(), c.getPackageName());
        if (mode == AppOpsManager.MODE_DEFAULT) {
            return c.checkCallingOrSelfPermission("android.permission.PACKAGE_USAGE_STATS")
                    == PackageManager.PERMISSION_GRANTED;
        }
        return mode == AppOpsManager.MODE_ALLOWED;
    }

    static long startOfDay() {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /** uid -> [mobileRx, mobileTx, wifiRx, wifiTx] */
    static Map<Integer, long[]> query(NetworkStatsManager nsm, long start, long end) {
        Map<Integer, long[]> out = new HashMap<>();
        collect(nsm, ConnectivityManager.TYPE_MOBILE, start, end, out, 0);
        collect(nsm, ConnectivityManager.TYPE_WIFI, start, end, out, 2);
        return out;
    }

    private static void collect(NetworkStatsManager nsm, int type, long start, long end,
                                Map<Integer, long[]> out, int off) {
        NetworkStats stats = null;
        try {
            stats = nsm.querySummary(type, null, start, end);
            NetworkStats.Bucket b = new NetworkStats.Bucket();
            while (stats.hasNextBucket()) {
                stats.getNextBucket(b);
                long[] v = out.get(b.getUid());
                if (v == null) {
                    v = new long[4];
                    out.put(b.getUid(), v);
                }
                v[off] += b.getRxBytes();
                v[off + 1] += b.getTxBytes();
            }
        } catch (Exception ignored) {
        } finally {
            if (stats != null) stats.close();
        }
    }

    static String label(Context ctx, int uid) {
        String cached = LABELS.get(uid);
        if (cached != null) return cached;
        String res;
        if (uid == NetworkStats.Bucket.UID_REMOVED) {
            res = "Apps désinstallées";
        } else if (uid == NetworkStats.Bucket.UID_TETHERING) {
            res = "Partage de connexion";
        } else if (uid == 0) {
            res = "Système (noyau)";
        } else if (uid == 1000) {
            res = "Android (système)";
        } else {
            PackageManager pm = ctx.getPackageManager();
            String[] pk = pm.getPackagesForUid(uid);
            if (pk == null || pk.length == 0) {
                res = "UID " + uid;
            } else {
                try {
                    ApplicationInfo ai = pm.getApplicationInfo(pk[0], 0);
                    res = pm.getApplicationLabel(ai).toString();
                    if (pk.length > 1) res += " (+" + (pk.length - 1) + ")";
                } catch (Exception e) {
                    res = pk[0];
                }
            }
        }
        LABELS.put(uid, res);
        return res;
    }

    static Drawable icon(Context ctx, int uid) {
        PackageManager pm = ctx.getPackageManager();
        try {
            String[] pk = pm.getPackagesForUid(uid);
            if (pk != null && pk.length > 0) return pm.getApplicationIcon(pk[0]);
        } catch (Exception ignored) {
        }
        return pm.getDefaultActivityIcon();
    }

    static String fmt(long b) {
        if (b < 1024) return b + " o";
        double k = b / 1024.0;
        if (k < 1024) return String.format(Locale.US, "%.0f Ko", k);
        double m = k / 1024.0;
        if (m < 1024) return String.format(Locale.US, "%.1f Mo", m);
        return String.format(Locale.US, "%.2f Go", m / 1024.0);
    }
}
