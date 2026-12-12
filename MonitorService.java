package com.datawatch.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.NetworkStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.TrafficStats;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class MonitorService extends Service {

    // Valeurs lues directement par l'écran (même processus) -> affichage instantané
    static volatile String nowSpeed = "↓ 0 o/s   ↑ 0 o/s";
    static volatile String nowApps = "En attente d'activité…";
    static volatile String logText = "";

    static final String CH_MON = "dw_monitor";
    static final String CH_ALERT = "dw_alert";
    private static final int ID_MON = 1;

    private static final long TICK_MS = 500;            // vitesse mesurée 2 fois par seconde
    private static final long BURST_BYTES = 20 * 1024;  // au-delà : on identifie l'app tout de suite
    private static final long IDLE_QUERY_MS = 3000;     // sinon : identification toutes les 3 s
    private static final long MERGE_MS = 5000;
    private static final long NOTIF_MS = 1000;
    private static final long SAVE_MS = 2000;
    private static final long WINDOW_MS = 30000;
    private static final long COOLDOWN_MS = 120000;

    private static class Entry {
        String time;
        int uid;
        String label;
        long mob, wifi, last;
    }

    private HandlerThread thread;
    private Handler h;
    private NetworkStatsManager nsm;
    private SharedPreferences sp;
    private NotificationManager nm;
    private boolean running = false;
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);

    // Vitesse globale
    private long prevRx = -1, prevTx = -1, prevTick = 0;
    private long lastActive = 0;
    private String lastApps = "";

    // Identification par application
    private Map<Integer, long[]> prev = null;
    private long prevQuery = 0;
    private long todayMob = 0, todayWifi = 0;

    private final LinkedList<Entry> entries = new LinkedList<>();
    private final Map<Integer, LinkedList<long[]>> windows = new HashMap<>();
    private final Map<Integer, Long> lastAlert = new HashMap<>();

    private long lastNotif = 0, lastSave = 0;
    private boolean dirty = false;
    private String lastNotifTitle = "", lastNotifText = "";

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            try {
                step();
            } catch (Exception ignored) {
            }
            h.postDelayed(this, TICK_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        nsm = (NetworkStatsManager) getSystemService(Context.NETWORK_STATS_SERVICE);
        nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        sp = getSharedPreferences("dw", MODE_PRIVATE);

        nm.createNotificationChannel(new NotificationChannel(CH_MON, "Surveillance",
                NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(CH_ALERT, "Alertes de consommation",
                NotificationManager.IMPORTANCE_HIGH));

        restoreLog();

        thread = new HandlerThread("dw-monitor");
        thread.start();
        h = new Handler(thread.getLooper());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(ID_MON, buildMonitorNotif("DataWatch", "Surveillance active…"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);

        if (!sp.getBoolean("enabled", true) || !Stats.hasAccess(this)) {
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!running) {
            running = true;
            h.post(tick);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        if (h != null) h.removeCallbacksAndMessages(null);
        if (thread != null) thread.quitSafely();
        sp.edit().putString("log", logText).apply();
        nowSpeed = "↓ 0 o/s   ↑ 0 o/s";
        nowApps = "Surveillance arrêtée";
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ------------------------------------------------------------ Notifications

    private PendingIntent openApp() {
        Intent i = new Intent(this, MainActivity.class);
        return PendingIntent.getActivity(this, 0, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification buildMonitorNotif(String title, String text) {
        return new Notification.Builder(this, CH_MON)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp())
                .build();
    }

    private void sendAlert(int uid, long bytes) {
        Notification n = new Notification.Builder(this, CH_ALERT)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("⚠ " + Stats.label(this, uid) + " utilise la connexion")
                .setContentText("+" + Stats.fmt(bytes) + " en 30 secondes")
                .setAutoCancel(true)
                .setContentIntent(openApp())
                .build();
        nm.notify(100 + (uid & 0xFFFF), n);
    }

    // ------------------------------------------------------------ Boucle rapide

    private void step() {
        long now = System.currentTimeMillis();

        // 1) Vitesse instantanée (compteurs du système, lecture très légère)
        long rx = TrafficStats.getTotalRxBytes();
        long tx = TrafficStats.getTotalTxBytes();
        long delta = 0;
        if (prevRx >= 0 && rx >= 0 && tx >= 0) {
            long drx = Math.max(0, rx - prevRx);
            long dtx = Math.max(0, tx - prevTx);
            double dt = Math.max(1, now - prevTick) / 1000.0;
            delta = drx + dtx;
            nowSpeed = "↓ " + Stats.fmt((long) (drx / dt)) + "/s   ↑ " + Stats.fmt((long) (dtx / dt)) + "/s";
            if (delta > 2048) lastActive = now;
        }
        prevRx = rx;
        prevTx = tx;
        prevTick = now;

        // 2) Identification de l'application : tout de suite si gros trafic, sinon toutes les 3 s
        if (delta >= BURST_BYTES || now - prevQuery >= IDLE_QUERY_MS) {
            attribute(now);
        }

        boolean recent = now - lastActive <= 3000 && !lastApps.isEmpty();
        nowApps = recent ? lastApps : "Aucun trafic détecté";

        // 3) Notification permanente (1 fois par seconde au maximum)
        if (now - lastNotif >= NOTIF_MS) {
            String title = recent ? nowSpeed + "  —  " + lastApps : "Aucun trafic détecté";
            String text = "Aujourd'hui : mobile " + Stats.fmt(todayMob) + " · Wi-Fi " + Stats.fmt(todayWifi);
            if (!title.equals(lastNotifTitle) || !text.equals(lastNotifText)) {
                nm.notify(ID_MON, buildMonitorNotif(title, text));
                lastNotifTitle = title;
                lastNotifText = text;
            }
            lastNotif = now;
        }

        // 4) Sauvegarde du journal (au maximum toutes les 2 s)
        if (dirty && now - lastSave >= SAVE_MS) {
            sp.edit().putString("log", logText).apply();
            lastSave = now;
            dirty = false;
        }
    }

    private void attribute(long now) {
        Map<Integer, long[]> cur = Stats.query(nsm, Stats.startOfDay(), now + 60000);

        long mobAll = 0, wifiAll = 0;
        for (long[] c : cur.values()) {
            mobAll += c[0] + c[1];
            wifiAll += c[2] + c[3];
        }
        todayMob = mobAll;
        todayWifi = wifiAll;

        if (prev != null) {
            List<long[]> ds = new ArrayList<>(); // uid, delta, mobDelta, wifiDelta
            for (Map.Entry<Integer, long[]> e : cur.entrySet()) {
                long[] c = e.getValue();
                long[] p = prev.get(e.getKey());
                long dm = (c[0] + c[1]) - (p == null ? 0 : p[0] + p[1]);
                long dw = (c[2] + c[3]) - (p == null ? 0 : p[2] + p[3]);
                if (dm < 0) dm = 0;
                if (dw < 0) dw = 0;
                if (dm + dw > 0) ds.add(new long[]{e.getKey(), dm + dw, dm, dw});
            }
            Collections.sort(ds, (a, b) -> Long.compare(b[1], a[1]));

            checkAlerts(now, ds);

            // Noms des applications actives + journal
            StringBuilder names = new StringBuilder();
            int shown = 0, logged = 0;
            for (long[] r : ds) {
                if (r[1] < 256) continue;
                if (shown < 3) {
                    if (shown > 0) names.append(", ");
                    names.append(Stats.label(this, (int) r[0]));
                    shown++;
                }
                if (logged < 5) {
                    addToLog(now, (int) r[0], r[2], r[3]);
                    logged++;
                }
            }
            if (shown > 0) lastApps = names.toString();
            if (logged > 0) {
                while (entries.size() > 100) entries.removeLast();
                logText = buildLog();
                dirty = true;
            }
        }
        prev = cur;
        prevQuery = now;
    }

    private void checkAlerts(long now, List<long[]> ds) {
        for (long[] r : ds) {
            int uid = (int) r[0];
            LinkedList<long[]> w = windows.get(uid);
            if (w == null) {
                w = new LinkedList<>();
                windows.put(uid, w);
            }
            w.add(new long[]{now, r[1]});
        }
        long thr = sp.getInt("thr_mb", 3) * 1024L * 1024L;
        Iterator<Map.Entry<Integer, LinkedList<long[]>>> it = windows.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, LinkedList<long[]>> e = it.next();
            LinkedList<long[]> w = e.getValue();
            while (!w.isEmpty() && w.getFirst()[0] < now - WINDOW_MS) w.removeFirst();
            if (w.isEmpty()) {
                it.remove();
                continue;
            }
            long sum = 0;
            for (long[] x : w) sum += x[1];
            if (sum >= thr) {
                Long last = lastAlert.get(e.getKey());
                if (last == null || now - last > COOLDOWN_MS) {
                    lastAlert.put(e.getKey(), now);
                    sendAlert(e.getKey(), sum);
                }
            }
        }
    }

    // ------------------------------------------------------------ Journal

    private void addToLog(long now, int uid, long mob, long wifi) {
        Entry found = null;
        for (Entry e : entries) {
            if (e.uid == uid && now - e.last <= MERGE_MS) {
                found = e;
                break;
            }
        }
        if (found != null) {
            entries.remove(found);
            found.mob += mob;
            found.wifi += wifi;
            found.last = now;
            found.time = timeFmt.format(new Date(now));
            entries.addFirst(found);
        } else {
            Entry e = new Entry();
            e.uid = uid;
            e.label = Stats.label(this, uid);
            e.mob = mob;
            e.wifi = wifi;
            e.last = now;
            e.time = timeFmt.format(new Date(now));
            entries.addFirst(e);
        }
    }

    private String buildLog() {
        StringBuilder sb = new StringBuilder();
        for (Entry e : entries) {
            sb.append(e.time).append('\t').append(e.uid).append('\t').append(e.label)
                    .append('\t').append(e.mob + e.wifi)
                    .append('\t').append(e.mob >= e.wifi ? "M" : "W").append('\n');
        }
        return sb.toString();
    }

    private void restoreLog() {
        String saved = sp.getString("log", "");
        for (String line : saved.split("\n")) {
            String[] p = line.split("\t");
            if (p.length < 5) continue;
            try {
                Entry e = new Entry();
                e.time = p[0];
                e.uid = Integer.parseInt(p[1]);
                e.label = p[2];
                long bytes = Long.parseLong(p[3]);
                if (p[4].equals("M")) e.mob = bytes;
                else e.wifi = bytes;
                e.last = 0;
                entries.add(e);
            } catch (Exception ignored) {
            }
        }
        if (!entries.isEmpty()) logText = buildLog();
    }
}
