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

    static final String CH_MON = "dw_monitor";
    static final String CH_ALERT = "dw_alert";
    private static final int ID_MON = 1;
    private static final long TICK_MS = 3000;
    private static final long WINDOW_MS = 30000;
    private static final long COOLDOWN_MS = 120000;

    private HandlerThread thread;
    private Handler h;
    private NetworkStatsManager nsm;
    private SharedPreferences sp;
    private NotificationManager nm;
    private boolean running = false;

    private Map<Integer, long[]> prev = null;
    private long prevTime = 0;
    private final LinkedList<String> log = new LinkedList<>();
    private final Map<Integer, LinkedList<long[]>> windows = new HashMap<>();
    private final Map<Integer, Long> lastAlert = new HashMap<>();

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            try {
                poll();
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

        NotificationChannel mon = new NotificationChannel(CH_MON, "Surveillance",
                NotificationManager.IMPORTANCE_LOW);
        nm.createNotificationChannel(mon);
        NotificationChannel alert = new NotificationChannel(CH_ALERT, "Alertes de consommation",
                NotificationManager.IMPORTANCE_HIGH);
        nm.createNotificationChannel(alert);

        String saved = sp.getString("log", "");
        for (String line : saved.split("\n")) {
            if (!line.isEmpty()) log.add(line);
        }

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
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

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

    private void poll() {
        long now = System.currentTimeMillis();
        Map<Integer, long[]> cur = Stats.query(nsm, Stats.startOfDay(), now + 60000);

        if (prev != null) {
            double dt = Math.max(1, now - prevTime) / 1000.0;
            List<long[]> ds = new ArrayList<>(); // uid, delta, mobDelta, wifiDelta
            long tot = 0;
            for (Map.Entry<Integer, long[]> e : cur.entrySet()) {
                long[] c = e.getValue();
                long[] p = prev.get(e.getKey());
                long dm = (c[0] + c[1]) - (p == null ? 0 : p[0] + p[1]);
                long dw = (c[2] + c[3]) - (p == null ? 0 : p[2] + p[3]);
                if (dm < 0) dm = 0;
                if (dw < 0) dw = 0;
                long d = dm + dw;
                if (d > 0) {
                    ds.add(new long[]{e.getKey(), d, dm, dw});
                    tot += d;
                }
            }
            Collections.sort(ds, (a, b) -> Long.compare(b[1], a[1]));

            // Fenêtre glissante de 30 s par application -> alertes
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

            // Texte "maintenant"
            String speedText = tot == 0 ? "0 o/s" : Stats.fmt((long) (tot / dt)) + "/s";
            String appsText;
            if (tot == 0) {
                appsText = "Aucun trafic détecté";
            } else {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < ds.size() && i < 3; i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(Stats.label(this, (int) ds.get(i)[0]));
                }
                appsText = sb.toString();
            }
            String nowText = tot == 0 ? appsText : "↕ " + speedText + "  —  " + appsText;

            // Journal
            String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(now));
            int added = 0;
            for (int i = 0; i < ds.size() && added < 5; i++) {
                long[] r = ds.get(i);
                if (r[1] < 256) continue;
                log.addFirst(time + "\t" + (int) r[0] + "\t" + Stats.label(this, (int) r[0])
                        + "\t+" + Stats.fmt(r[1]) + "\t" + (r[2] >= r[3] ? "M" : "W"));
                added++;
            }
            while (log.size() > 100) log.removeLast();
            StringBuilder lg = new StringBuilder();
            for (String s : log) lg.append(s).append('\n');

            sp.edit().putString("now_speed", speedText).putString("now_apps", appsText)
                    .putString("log", lg.toString()).apply();

            // Notification permanente
            long mobAll = 0, wifiAll = 0;
            for (long[] c : cur.values()) {
                mobAll += c[0] + c[1];
                wifiAll += c[2] + c[3];
            }
            nm.notify(ID_MON, buildMonitorNotif(nowText,
                    "Aujourd'hui : mobile " + Stats.fmt(mobAll) + " · Wi-Fi " + Stats.fmt(wifiAll)));
        }
        prev = cur;
        prevTime = now;
    }
}
