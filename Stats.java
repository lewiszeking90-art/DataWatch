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

    // ------------------------------------------------------------ Autorisation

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

    // ------------------------------------------------------------ Dates

    static long startOfDay() {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    static long hourStart(long t) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(t);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /** Début du cycle de forfait en cours (jour de renouvellement 1..28). */
    static long cycleStart(int day) {
        Calendar c = Calendar.getInstance();
        if (day > c.get(Calendar.DAY_OF_MONTH)) c.add(Calendar.MONTH, -1);
        int max = c.getActualMaximum(Calendar.DAY_OF_MONTH);
        c.set(Calendar.DAY_OF_MONTH, Math.min(day, max));
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    static long cycleEnd(int day) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(cycleStart(day));
        c.set(Calendar.DAY_OF_MONTH, 1);
        c.add(Calendar.MONTH, 1);
        int max = c.getActualMaximum(Calendar.DAY_OF_MONTH);
        c.set(Calendar.DAY_OF_MONTH, Math.min(day, max));
        return c.getTimeInMillis();
    }

    // ------------------------------------------------------------ Statistiques

    /**
     * uid -> [mobile premier plan, mobile arrière-plan, wifi premier plan, wifi arrière-plan]
     * (octets reçus + envoyés)
     */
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
                int slot = b.getState() == NetworkStats.Bucket.STATE_FOREGROUND ? 0 : 1;
                v[off + slot] += b.getRxBytes() + b.getTxBytes();
            }
        } catch (Exception ignored) {
        } finally {
            if (stats != null) stats.close();
        }
    }

    /** Total de l'appareil (tous usages) sur une période, pour un type de réseau. */
    static long deviceTotal(NetworkStatsManager nsm, int type, long start, long end) {
        try {
            NetworkStats.Bucket b = nsm.querySummaryForDevice(type, null, start, end);
            return b.getRxBytes() + b.getTxBytes();
        } catch (Exception e) {
            return 0;
        }
    }

    static long mob(long[] v) { return v[0] + v[1]; }

    static long wifi(long[] v) { return v[2] + v[3]; }

    static long fg(long[] v) { return v[0] + v[2]; }

    static long bg(long[] v) { return v[1] + v[3]; }

    static long total(long[] v) { return v[0] + v[1] + v[2] + v[3]; }

    // ------------------------------------------------------------ Applications

    static String pkg(Context ctx, int uid) {
        if (uid < 10000) return null;
        try {
            String[] pk = ctx.getPackageManager().getPackagesForUid(uid);
            if (pk != null && pk.length > 0) return pk[0];
        } catch (Exception ignored) {
        }
        return null;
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

    // ------------------------------------------------------------ Format

    static String fmt(long b) {
        if (b < 1024) return b + " o";
        double k = b / 1024.0;
        if (k < 1024) return String.format(Locale.US, "%.0f Ko", k);
        double m = k / 1024.0;
        if (m < 1024) return String.format(Locale.US, "%.1f Mo", m);
        return String.format(Locale.US, "%.2f Go", m / 1024.0);
    }

    /** Vitesse : jamais en octets bruts (0 Ko/s plutôt que 0 o/s). */
    static String fmtSpeed(long b) {
        if (b <= 0) return "0 Ko/s";
        if (b < 1024) return "< 1 Ko/s";
        return fmt(b) + "/s";
    }

    static String fmtGb(float gb) {
        if (gb == (int) gb) return ((int) gb) + " Go";
        return String.format(Locale.US, "%.1f Go", gb);
    }
}
