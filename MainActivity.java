package com.datawatch.app;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.usage.NetworkStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int BG = 0xFF0D1117, CARD = 0xFF161B22, TRACK = 0xFF21262D,
            TXT = 0xFFE6EDF3, MUTED = 0xFF8B949E, CYAN = 0xFF4FC3F7, GREEN = 0xFF3FB950,
            RED = 0xFFF85149, ORANGE = 0xFFF0883E, DARK = 0xFF0D1117;
    private static final int MOB = ORANGE, WIFI = CYAN;
    private static final int MATCH = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    private static final int[] THR = {1, 3, 10, 50};
    private static final String[] PERIODS = {"Aujourd'hui", "24 h", "7 jours", "30 jours"};

    private SharedPreferences prefs;
    private NetworkStatsManager nsm;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService ex = Executors.newSingleThreadExecutor();

    private int period = 0;
    private String lastLog = null;
    private boolean updating = false;
    private ObjectAnimator pulse;

    private TextView statusPill, liveSpeed, liveApps, heroTotal, heroSub, heroMob, heroWifi;
    private View liveDot;
    private LinearLayout permCard, liveBox, totalsBox;
    private Switch toggle;
    private Button battBtn;
    private final TextView[] tabs = new TextView[4];
    private final TextView[] chips = new TextView[4];

    private static class Row {
        int uid;
        String name;
        Drawable icon;
        long mob, wifi;
        long total() { return mob + wifi; }
    }

    private long lastRender = 0;

    private final Runnable refreshLive = new Runnable() {
        @Override
        public void run() {
            liveSpeed.setText(MonitorService.nowSpeed);
            liveApps.setText(MonitorService.nowApps);
            String log = MonitorService.logText;
            if (log.isEmpty()) log = prefs.getString("log", "");
            long t = SystemClock.uptimeMillis();
            if (!log.equals(lastLog) && t - lastRender >= 600) {
                lastLog = log;
                lastRender = t;
                renderLive(log);
            }
            handler.postDelayed(this, 300);
        }
    };

    // ------------------------------------------------------- Cycle de vie

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("dw", MODE_PRIVATE);
        nsm = (NetworkStatsManager) getSystemService(Context.NETWORK_STATS_SERVICE);
        buildUi();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean ok = Stats.hasAccess(this);
        if (ok && prefs.getBoolean("enabled", true)) startMonitor();
        refreshUi(ok);
        lastLog = null;
        handler.post(refreshLive);
        if (pulse == null) {
            pulse = ObjectAnimator.ofFloat(liveDot, "alpha", 1f, 0.2f);
            pulse.setDuration(900);
            pulse.setRepeatCount(ValueAnimator.INFINITE);
            pulse.setRepeatMode(ValueAnimator.REVERSE);
        }
        pulse.start();
        if (ok) loadTotals();
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refreshLive);
        if (pulse != null) pulse.cancel();
    }

    private void startMonitor() {
        startForegroundService(new Intent(this, MonitorService.class));
    }

    private void stopMonitor() {
        stopService(new Intent(this, MonitorService.class));
    }

    // ------------------------------------------------------------ Helpers UI

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private LinearLayout col() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView tv(String text, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(0, dp(2), 0, dp(2));
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView label(String text) {
        TextView t = tv(text, 11, MUTED, true);
        t.setLetterSpacing(0.1f);
        return t;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = col();
        c.setBackground(rounded(CARD, 16));
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams p = lp(MATCH, WRAP);
        p.bottomMargin = dp(12);
        parent.addView(c, p);
        return c;
    }

    private View dot(int color, int sizeDp) {
        View v = new View(this);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        v.setBackground(g);
        v.setLayoutParams(lp(dp(sizeDp), dp(sizeDp)));
        return v;
    }

    private Button primary(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(DARK);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(rounded(CYAN, 12));
        b.setStateListAnimator(null);
        b.setOnClickListener(l);
        return b;
    }

    // ------------------------------------------------------------ Interface

    private void buildUi() {
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        LinearLayout root = col();
        root.setPadding(dp(16), dp(20), dp(16), dp(32));
        sv.addView(root);

        // En-tête
        LinearLayout head = row();
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_logo);
        logo.setBackground(rounded(0xFF0B1F3A, 14));
        logo.setClipToOutline(true);
        head.addView(logo, lp(dp(52), dp(52)));
        LinearLayout titles = col();
        titles.addView(tv("DataWatch", 24, TXT, true));
        titles.addView(tv("Où part ta connexion ?", 13, MUTED, false));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, WRAP, 1f);
        tl.leftMargin = dp(14);
        head.addView(titles, tl);
        root.addView(head);

        statusPill = tv("", 12, GREEN, true);
        statusPill.setPadding(dp(12), dp(6), dp(12), dp(6));
        LinearLayout.LayoutParams sl = lp(WRAP, WRAP);
        sl.topMargin = dp(14);
        sl.bottomMargin = dp(14);
        root.addView(statusPill, sl);

        // Carte autorisation
        permCard = card(root);
        permCard.addView(tv("Autorisation requise", 16, TXT, true));
        TextView pt = tv("Pour voir quelle application consomme tes données, Android demande "
                + "d'activer DataWatch dans « Accès à l'usage ». Active-le, puis reviens ici.",
                13, MUTED, false);
        pt.setPadding(0, dp(4), 0, dp(12));
        permCard.addView(pt);
        permCard.addView(primary("Autoriser l'accès", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            }
        }));

        // Carte en direct
        LinearLayout live = card(root);
        LinearLayout lh = row();
        liveDot = dot(RED, 10);
        lh.addView(liveDot);
        TextView ll = label("EN DIRECT");
        ll.setPadding(dp(8), 0, 0, 0);
        lh.addView(ll);
        live.addView(lh);
        liveSpeed = tv("↓ 0 o/s   ↑ 0 o/s", 22, TXT, true);
        live.addView(liveSpeed);
        liveApps = tv("En attente d'activité…", 14, MUTED, false);
        live.addView(liveApps);
        liveBox = col();
        LinearLayout.LayoutParams lbp = lp(MATCH, WRAP);
        lbp.topMargin = dp(10);
        live.addView(liveBox, lbp);

        // Carte consommation
        LinearLayout hero = card(root);
        LinearLayout tabRow = row();
        tabRow.setBackground(rounded(TRACK, 12));
        tabRow.setPadding(dp(3), dp(3), dp(3), dp(3));
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView t = tv(PERIODS[i], 12, MUTED, true);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(8), 0, dp(8));
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    period = idx;
                    refreshTabs();
                    loadTotals();
                }
            });
            tabs[i] = t;
            tabRow.addView(t, new LinearLayout.LayoutParams(0, WRAP, 1f));
        }
        hero.addView(tabRow);

        heroSub = label("CONSOMMATION");
        heroSub.setPadding(0, dp(14), 0, 0);
        hero.addView(heroSub);
        heroTotal = tv("—", 34, TXT, true);
        hero.addView(heroTotal);

        LinearLayout split = row();
        split.addView(dot(MOB, 9));
        heroMob = tv("Mobile —", 13, TXT, false);
        heroMob.setPadding(dp(6), 0, dp(18), 0);
        split.addView(heroMob);
        split.addView(dot(WIFI, 9));
        heroWifi = tv("Wi-Fi —", 13, TXT, false);
        heroWifi.setPadding(dp(6), 0, 0, 0);
        split.addView(heroWifi);
        hero.addView(split);
        refreshTabs();

        // Carte applications
        LinearLayout apps = card(root);
        apps.addView(label("PAR APPLICATION"));
        totalsBox = col();
        apps.addView(totalsBox);

        // Carte réglages
        LinearLayout set = card(root);
        set.addView(label("RÉGLAGES"));

        toggle = new Switch(this);
        toggle.setText("Surveillance en arrière-plan");
        toggle.setTextColor(TXT);
        toggle.setTextSize(15);
        toggle.setPadding(0, dp(10), 0, dp(10));
        toggle.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                if (updating) return;
                prefs.edit().putBoolean("enabled", on).apply();
                if (on) {
                    if (Stats.hasAccess(MainActivity.this)) startMonitor();
                } else {
                    stopMonitor();
                }
                refreshUi(Stats.hasAccess(MainActivity.this));
            }
        });
        set.addView(toggle);

        set.addView(tv("Alerte si une app dépasse (en 30 secondes)", 13, MUTED, false));
        LinearLayout chipRow = row();
        for (int i = 0; i < THR.length; i++) {
            final int mb = THR[i];
            TextView c = tv(mb + " Mo", 13, MUTED, true);
            c.setGravity(Gravity.CENTER);
            c.setPadding(0, dp(9), 0, dp(9));
            c.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    prefs.edit().putInt("thr_mb", mb).apply();
                    refreshUi(Stats.hasAccess(MainActivity.this));
                }
            });
            chips[i] = c;
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, WRAP, 1f);
            cp.rightMargin = dp(i < THR.length - 1 ? 8 : 0);
            chipRow.addView(c, cp);
        }
        LinearLayout.LayoutParams crp = lp(MATCH, WRAP);
        crp.topMargin = dp(8);
        crp.bottomMargin = dp(8);
        set.addView(chipRow, crp);

        battBtn = primary("Garder la surveillance active (batterie)", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                    i.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Exception e) {
                    startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                }
            }
        });
        LinearLayout.LayoutParams bp = lp(MATCH, WRAP);
        bp.topMargin = dp(6);
        set.addView(battBtn, bp);

        setContentView(sv);
    }

    private void refreshTabs() {
        for (int i = 0; i < 4; i++) {
            if (i == period) {
                tabs[i].setBackground(rounded(CYAN, 10));
                tabs[i].setTextColor(DARK);
            } else {
                tabs[i].setBackground(null);
                tabs[i].setTextColor(MUTED);
            }
        }
        heroSub.setText("CONSOMMATION · " + PERIODS[period].toUpperCase());
    }

    private void refreshUi(boolean access) {
        boolean enabled = prefs.getBoolean("enabled", true);
        permCard.setVisibility(access ? View.GONE : View.VISIBLE);

        if (!access) {
            statusPill.setText("●  Autorisation nécessaire");
            statusPill.setTextColor(ORANGE);
            statusPill.setBackground(rounded(0x33F0883E, 20));
        } else if (enabled) {
            statusPill.setText("●  Surveillance active en arrière-plan");
            statusPill.setTextColor(GREEN);
            statusPill.setBackground(rounded(0x333FB950, 20));
        } else {
            statusPill.setText("●  Surveillance arrêtée");
            statusPill.setTextColor(MUTED);
            statusPill.setBackground(rounded(0x338B949E, 20));
        }

        updating = true;
        toggle.setChecked(enabled);
        updating = false;
        toggle.setEnabled(access);

        int thr = prefs.getInt("thr_mb", 3);
        for (int i = 0; i < THR.length; i++) {
            if (THR[i] == thr) {
                chips[i].setBackground(rounded(CYAN, 10));
                chips[i].setTextColor(DARK);
            } else {
                chips[i].setBackground(rounded(TRACK, 10));
                chips[i].setTextColor(MUTED);
            }
        }

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        battBtn.setVisibility(pm.isIgnoringBatteryOptimizations(getPackageName())
                ? View.GONE : View.VISIBLE);
    }

    // ------------------------------------------------------------ En direct

    private void renderLive(String log) {
        liveBox.removeAllViews();
        int count = 0;
        for (String line : log.split("\n")) {
            String[] p = line.split("\t");
            if (p.length < 5) continue;
            if (count >= 10) break;
            int uid;
            long bytes;
            try {
                uid = Integer.parseInt(p[1]);
                bytes = Long.parseLong(p[3]);
            } catch (Exception e) {
                continue;
            }
            boolean mobile = p[4].equals("M");

            LinearLayout item = row();
            item.setPadding(0, dp(6), 0, dp(6));
            ImageView ic = new ImageView(this);
            ic.setImageDrawable(Stats.icon(this, uid));
            item.addView(ic, lp(dp(30), dp(30)));

            LinearLayout mid = col();
            mid.addView(oneLine(tv(p[2], 14, TXT, true)));
            mid.addView(tv(p[0] + "  ·  " + (mobile ? "Données mobiles" : "Wi-Fi"),
                    11, MUTED, false));
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, WRAP, 1f);
            mp.leftMargin = dp(12);
            item.addView(mid, mp);

            item.addView(tv("+" + Stats.fmt(bytes), 14, mobile ? MOB : WIFI, true));
            liveBox.addView(item);
            count++;
        }
        if (count == 0) {
            liveBox.addView(tv("Aucune activité enregistrée pour l'instant.", 13, MUTED, false));
        }
    }

    private TextView oneLine(TextView t) {
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    // ------------------------------------------------------------ Totaux

    private long periodStart() {
        long now = System.currentTimeMillis();
        switch (period) {
            case 1: return now - 24L * 3600 * 1000;
            case 2: return now - 7L * 24 * 3600 * 1000;
            case 3: return now - 30L * 24 * 3600 * 1000;
            default: return Stats.startOfDay();
        }
    }

    private void loadTotals() {
        if (!Stats.hasAccess(this)) return;
        final long start = periodStart();
        final long end = System.currentTimeMillis() + 60000;
        ex.execute(new Runnable() {
            @Override
            public void run() {
                Map<Integer, long[]> m = Stats.query(nsm, start, end);
                final List<Row> rows = new ArrayList<>();
                long mobAll = 0, wifiAll = 0;
                for (Map.Entry<Integer, long[]> e : m.entrySet()) {
                    long[] v = e.getValue();
                    Row r = new Row();
                    r.uid = e.getKey();
                    r.mob = v[0] + v[1];
                    r.wifi = v[2] + v[3];
                    if (r.total() <= 0) continue;
                    r.name = Stats.label(MainActivity.this, r.uid);
                    rows.add(r);
                    mobAll += r.mob;
                    wifiAll += r.wifi;
                }
                Collections.sort(rows, (a, b) -> Long.compare(b.total(), a.total()));
                for (int i = 0; i < rows.size() && i < 40; i++) {
                    rows.get(i).icon = Stats.icon(MainActivity.this, rows.get(i).uid);
                }
                final long fm = mobAll, fw = wifiAll;
                handler.post(new Runnable() {
                    @Override
                    public void run() { renderTotals(fm, fw, rows); }
                });
            }
        });
    }

    private void renderTotals(long mobAll, long wifiAll, List<Row> rows) {
        heroTotal.setText(Stats.fmt(mobAll + wifiAll));
        heroMob.setText("Mobile " + Stats.fmt(mobAll));
        heroWifi.setText("Wi-Fi " + Stats.fmt(wifiAll));

        totalsBox.removeAllViews();
        if (rows.isEmpty()) {
            totalsBox.addView(tv("Aucune donnée pour cette période.", 13, MUTED, false));
            return;
        }
        long max = rows.get(0).total();
        int n = Math.min(rows.size(), 40);
        for (int i = 0; i < n; i++) {
            Row r = rows.get(i);

            LinearLayout item = row();
            item.setPadding(0, dp(8), 0, dp(8));

            ImageView ic = new ImageView(this);
            ic.setImageDrawable(r.icon);
            item.addView(ic, lp(dp(40), dp(40)));

            LinearLayout colr = col();
            LinearLayout top = row();
            TextView name = oneLine(tv(r.name, 15, TXT, true));
            top.addView(name, new LinearLayout.LayoutParams(0, WRAP, 1f));
            top.addView(tv(Stats.fmt(r.total()), 15, TXT, true));
            colr.addView(top);

            LinearLayout track = row();
            track.setBackground(rounded(TRACK, 3));
            track.setClipToOutline(true);
            View mv = new View(this);
            mv.setBackgroundColor(MOB);
            track.addView(mv, new LinearLayout.LayoutParams(0, MATCH, (float) r.mob));
            View wv = new View(this);
            wv.setBackgroundColor(WIFI);
            track.addView(wv, new LinearLayout.LayoutParams(0, MATCH, (float) r.wifi));
            View sp = new View(this);
            track.addView(sp, new LinearLayout.LayoutParams(0, MATCH, (float) (max - r.total())));
            LinearLayout.LayoutParams tp = lp(MATCH, dp(6));
            tp.topMargin = dp(5);
            tp.bottomMargin = dp(4);
            colr.addView(track, tp);

            colr.addView(tv("Mobile " + Stats.fmt(r.mob) + "  ·  Wi-Fi " + Stats.fmt(r.wifi),
                    12, MUTED, false));

            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, WRAP, 1f);
            cp.leftMargin = dp(12);
            item.addView(colr, cp);
            totalsBox.addView(item);
        }
    }
}
