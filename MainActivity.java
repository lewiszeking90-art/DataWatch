package com.datawatch.app;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.usage.NetworkStatsManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;

public class MainActivity extends Activity {

    // ------------------------------------------------------------ Style
    private static final int BG = 0xFF0B0F14, CARD = 0xFF151B23, TRACK = 0xFF222B38,
            NAV = 0xFF10161D, TXT = 0xFFEAF0F7, MUTED = 0xFF8795A8, CYAN = 0xFF5CC8FF,
            GREEN = 0xFF3DD68C, RED = 0xFFFF6B6B, ORANGE = 0xFFFFA14A, DARK = 0xFF0B0F14;
    private static final int MOB = ORANGE, WIFI = CYAN;
    private static final int MATCH = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final Typeface LIGHT = Typeface.create("sans-serif-light", Typeface.NORMAL);

    private static final int[] THR = {1, 3, 10, 50};
    private static final String[] THR_NAMES = {"1 Mo", "3 Mo", "10 Mo", "50 Mo"};
    private static final String[] PERIODS = {"Aujourd'hui", "24 h", "7 jours", "30 jours"};
    private static final String[] FILTERS = {"Tout", "Mobile", "Wi-Fi"};

    // ------------------------------------------------------------ État
    private SharedPreferences prefs;
    private NetworkStatsManager nsm;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService ex = Executors.newSingleThreadExecutor();

    private int period = 0, filter = 0, currentPage = 0, selHour = 23, selToken = 0;
    private String lastLog = null;
    private long lastRender = 0;
    private boolean updating = false;
    private ObjectAnimator pulse;

    private volatile List<Row> lastRows = new ArrayList<>();
    private long[] histMob = new long[24], histWifi = new long[24];
    private long histH0 = 0;

    // ------------------------------------------------------------ Vues
    private final ScrollView[] pages = new ScrollView[5];
    private final ImageView[] navIcons = new ImageView[5];
    private final TextView[] navLabels = new TextView[5];

    // Direct
    private TextView statusPill, liveSpeed, liveApps, todayMobView, todayWifiView;
    private TextView planValue, planCaption;
    private View liveDot, planFill, planRest;
    private LinearLayout permCard, liveBox, planTrack;
    private Button planBtn;

    // Historique
    private BarChart chart;
    private TextView histSummary, histPeak, histCaption, histDetail;

    // Apps
    private final TextView[] periodTabs = new TextView[4];
    private final TextView[] filterTabs = new TextView[3];
    private TextView appsLabel, appsTotal, appsMob, appsWifi;
    private LinearLayout totalsBox;

    // Réglages
    private Switch swMonitor, swAwake;
    private final TextView[] thrTabs = new TextView[4];
    private TextView planSetting;
    private View battRow;

    private static class Row {
        int uid;
        String name;
        Drawable icon;
        long[] v;
        long total() { return Stats.total(v); }
    }

    // ------------------------------------------------------------ Cycle de vie

    private final Runnable refreshLive = new Runnable() {
        @Override
        public void run() {
            liveSpeed.setText(MonitorService.nowSpeed);
            liveApps.setText(MonitorService.nowApps);
            long m = MonitorService.todayMobB, w = MonitorService.todayWifiB;
            if (m > 0 || w > 0) {
                todayMobView.setText(Stats.fmt(m));
                todayWifiView.setText(Stats.fmt(w));
            }
            String log = MonitorService.logText;
            if (log.isEmpty()) log = prefs.getString("log", "");
            long t = SystemClock.uptimeMillis();
            if (!log.equals(lastLog) && t - lastRender >= 600) {
                lastLog = log;
                lastRender = t;
                renderLive(log);
            }
            if (currentPage == 3) {
                long t2 = SystemClock.uptimeMillis();
                if (t2 - lastFwRender >= 800) {
                    lastFwRender = t2;
                    refreshFirewallUi();
                    if (FirewallService.version != lastFwVersion) {
                        lastFwVersion = FirewallService.version;
                        renderAttempts();
                    }
                }
            }
            handler.postDelayed(this, 300);
        }
    };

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
        if (ok) {
            loadToday();
            loadTotals();
            loadPlan();
            if (currentPage == 1) loadHistory();
        }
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

    private LinearLayout.LayoutParams lpm(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(dp(l), dp(t), dp(r), dp(b));
        return p;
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

    /** weight : 0 normal, 1 medium, 2 fin */
    private TextView tv(String text, int size, int color, int weight) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(0, dp(2), 0, dp(2));
        t.setTypeface(weight == 1 ? MEDIUM : weight == 2 ? LIGHT : Typeface.DEFAULT);
        return t;
    }

    private TextView label(String text) {
        TextView t = tv(text, 11, MUTED, 1);
        t.setLetterSpacing(0.12f);
        return t;
    }

    private TextView oneLine(TextView t) {
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = col();
        c.setBackground(rounded(CARD, 20));
        c.setPadding(dp(18), dp(16), dp(18), dp(16));
        parent.addView(c, lpm(MATCH, WRAP, 0, 0, 0, 12));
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

    private View block(int color) {
        View v = new View(this);
        v.setBackgroundColor(color);
        return v;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(TRACK);
        v.setLayoutParams(lp(MATCH, dp(1)));
        return v;
    }

    private Button primary(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(DARK);
        b.setTypeface(MEDIUM);
        b.setBackground(rounded(CYAN, 14));
        b.setStateListAnimator(null);
        b.setOnClickListener(l);
        return b;
    }

    private Button ghost(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(CYAN);
        b.setTypeface(MEDIUM);
        b.setBackground(rounded(TRACK, 14));
        b.setStateListAnimator(null);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout pageBox() {
        LinearLayout c = col();
        c.setPadding(dp(20), dp(24), dp(20), dp(28));
        return c;
    }

    private ScrollView scroll(LinearLayout c) {
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setBackgroundColor(BG);
        sv.addView(c);
        return sv;
    }

    private LinearLayout title(String t, String sub) {
        LinearLayout b = col();
        b.addView(tv(t, 28, TXT, 2));
        b.addView(tv(sub, 13, MUTED, 0));
        b.setPadding(0, 0, 0, dp(16));
        return b;
    }

    private LinearLayout segment(String[] names, TextView[] holder, final IntConsumer onPick) {
        LinearLayout box = row();
        box.setBackground(rounded(TRACK, 14));
        box.setPadding(dp(3), dp(3), dp(3), dp(3));
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView t = tv(names[i], 12, MUTED, 1);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(9), 0, dp(9));
            t.setOnClickListener(v -> onPick.accept(idx));
            holder[i] = t;
            box.addView(t, new LinearLayout.LayoutParams(0, WRAP, 1f));
        }
        return box;
    }

    private void styleSeg(TextView[] t, int sel) {
        for (int i = 0; i < t.length; i++) {
            if (i == sel) {
                t[i].setBackground(rounded(CYAN, 11));
                t[i].setTextColor(DARK);
            } else {
                t[i].setBackground(null);
                t[i].setTextColor(MUTED);
            }
        }
    }

    private Switch makeSwitch() {
        Switch s = new Switch(this);
        s.setThumbTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{CYAN, 0xFFB0BAC6}));
        s.setTrackTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{0x665CC8FF, 0x44FFFFFF}));
        return s;
    }

    private LinearLayout settingRow(String title, String sub, View right) {
        LinearLayout r = row();
        r.setPadding(0, dp(12), 0, dp(12));
        LinearLayout left = col();
        left.addView(tv(title, 15, TXT, 1));
        if (sub != null) left.addView(tv(sub, 12, MUTED, 0));
        r.addView(left, new LinearLayout.LayoutParams(0, WRAP, 1f));
        if (right != null) {
            LinearLayout.LayoutParams p = lp(WRAP, WRAP);
            p.leftMargin = dp(12);
            r.addView(right, p);
        }
        return r;
    }

    private LinearLayout mini(String name, int color, TextView value) {
        LinearLayout c = col();
        c.setBackground(rounded(CARD, 20));
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout h = row();
        h.addView(dot(color, 8));
        TextView l = label(name);
        l.setPadding(dp(8), 0, 0, 0);
        h.addView(l);
        c.addView(h);
        value.setPadding(0, dp(8), 0, 0);
        c.addView(value);
        return c;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    // ------------------------------------------------------------ Construction

    private void buildUi() {
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(NAV);

        LinearLayout frame = col();
        frame.setBackgroundColor(BG);

        FrameLayout host = new FrameLayout(this);
        pages[0] = buildLivePage();
        pages[1] = buildHistoryPage();
        pages[2] = buildAppsPage();
        pages[3] = buildFirewallPage();
        pages[4] = buildSettingsPage();
        for (ScrollView p : pages) {
            p.setVisibility(View.GONE);
            host.addView(p, new FrameLayout.LayoutParams(MATCH, MATCH));
        }
        frame.addView(host, new LinearLayout.LayoutParams(MATCH, 0, 1f));

        int[] iconsRes = {R.drawable.ic_nav_live, R.drawable.ic_nav_history,
                R.drawable.ic_nav_apps, R.drawable.ic_nav_shield, R.drawable.ic_nav_settings};
        String[] names = {"Direct", "Historique", "Apps", "Pare-feu", "Réglages"};
        LinearLayout nav = row();
        nav.setBackgroundColor(NAV);
        nav.setPadding(0, dp(8), 0, dp(8));
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            LinearLayout item = col();
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            ImageView ic = new ImageView(this);
            ic.setImageResource(iconsRes[i]);
            item.addView(ic, lp(dp(24), dp(24)));
            TextView lb = tv(names[i], 10, MUTED, 1);
            lb.setGravity(Gravity.CENTER);
            item.addView(lb);
            item.setOnClickListener(v -> showPage(idx));
            navIcons[i] = ic;
            navLabels[i] = lb;
            nav.addView(item, new LinearLayout.LayoutParams(0, WRAP, 1f));
        }
        frame.addView(nav, lp(MATCH, WRAP));

        setContentView(frame);
        showPage(0);
    }

    private void showPage(int i) {
        currentPage = i;
        for (int k = 0; k < 5; k++) {
            pages[k].setVisibility(k == i ? View.VISIBLE : View.GONE);
            int col = k == i ? CYAN : MUTED;
            navIcons[k].setColorFilter(col, PorterDuff.Mode.SRC_IN);
            navLabels[k].setTextColor(col);
        }
        if (!Stats.hasAccess(this)) return;
        if (i == 0) loadPlan();
        else if (i == 1) loadHistory();
        else if (i == 2) loadTotals();
        else if (i == 3) {
            loadFirewallApps();
            lastFwVersion = -1;
        }
    }

    // ---- Page Direct

    private ScrollView buildLivePage() {
        LinearLayout c = pageBox();

        LinearLayout head = row();
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_logo);
        logo.setBackground(rounded(0xFF0B1F3A, 14));
        logo.setClipToOutline(true);
        head.addView(logo, lp(dp(44), dp(44)));
        LinearLayout titles = col();
        titles.addView(tv("DataWatch", 22, TXT, 1));
        titles.addView(tv("Où part ta connexion ?", 12, MUTED, 0));
        head.addView(titles, lpm(0, WRAP, 12, 0, 0, 0));
        ((LinearLayout.LayoutParams) titles.getLayoutParams()).weight = 1f;
        statusPill = tv("", 11, GREEN, 1);
        statusPill.setPadding(dp(10), dp(5), dp(10), dp(5));
        head.addView(statusPill);
        c.addView(head, lpm(MATCH, WRAP, 0, 0, 0, 16));

        permCard = card(c);
        permCard.addView(tv("Autorisation requise", 16, TXT, 1));
        TextView pt = tv("Pour voir quelle application consomme tes données, Android demande "
                + "d'activer DataWatch dans « Accès à l'usage ». Active-le, puis reviens ici.",
                13, MUTED, 0);
        pt.setPadding(0, dp(4), 0, dp(12));
        permCard.addView(pt);
        permCard.addView(primary("Autoriser l'accès", v ->
                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))));

        LinearLayout live = card(c);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF1B2D4A, 0xFF121A28});
        g.setCornerRadius(dp(22));
        live.setBackground(g);
        LinearLayout lh = row();
        liveDot = dot(RED, 8);
        lh.addView(liveDot);
        TextView ll = label("EN DIRECT");
        ll.setPadding(dp(8), 0, 0, 0);
        lh.addView(ll);
        live.addView(lh);
        liveSpeed = tv("↓ 0 o/s   ↑ 0 o/s", 26, TXT, 2);
        liveSpeed.setPadding(0, dp(10), 0, dp(2));
        live.addView(liveSpeed);
        liveApps = tv("En attente d'activité…", 14, MUTED, 0);
        live.addView(liveApps);

        LinearLayout two = row();
        todayMobView = tv("—", 20, TXT, 2);
        todayWifiView = tv("—", 20, TXT, 2);
        two.addView(mini("MOBILE · AUJOURD'HUI", MOB, todayMobView), lpm(0, WRAP, 0, 0, 6, 0));
        two.addView(mini("WI-FI · AUJOURD'HUI", WIFI, todayWifiView), lpm(0, WRAP, 6, 0, 0, 0));
        ((LinearLayout.LayoutParams) two.getChildAt(0).getLayoutParams()).weight = 1f;
        ((LinearLayout.LayoutParams) two.getChildAt(1).getLayoutParams()).weight = 1f;
        c.addView(two, lpm(MATCH, WRAP, 0, 0, 0, 12));

        LinearLayout plan = card(c);
        plan.addView(label("FORFAIT MOBILE"));
        planValue = tv("", 24, TXT, 2);
        planValue.setPadding(0, dp(8), 0, dp(8));
        plan.addView(planValue);
        planTrack = row();
        planTrack.setBackground(rounded(TRACK, 5));
        planTrack.setClipToOutline(true);
        planFill = block(GREEN);
        planRest = new View(this);
        planTrack.addView(planFill, new LinearLayout.LayoutParams(0, MATCH, 0.001f));
        planTrack.addView(planRest, new LinearLayout.LayoutParams(0, MATCH, 1f));
        plan.addView(planTrack, lp(MATCH, dp(10)));
        planCaption = tv("", 12, MUTED, 0);
        planCaption.setPadding(0, dp(8), 0, 0);
        plan.addView(planCaption);
        planBtn = ghost("Configurer mon forfait", v -> showPlanDialog());
        plan.addView(planBtn, lpm(MATCH, WRAP, 0, 8, 0, 0));

        LinearLayout rec = card(c);
        rec.addView(label("ACTIVITÉ RÉCENTE"));
        liveBox = col();
        rec.addView(liveBox);

        return scroll(c);
    }

    // ---- Page Historique

    private ScrollView buildHistoryPage() {
        LinearLayout c = pageBox();
        c.addView(title("Historique", "Les 24 dernières heures"));

        LinearLayout cc = card(c);
        cc.addView(label("TOTAL 24 H"));
        histSummary = tv("—", 30, TXT, 2);
        cc.addView(histSummary);
        histPeak = tv("", 13, MUTED, 0);
        cc.addView(histPeak);
        chart = new BarChart(this);
        chart.setOnSelect(i -> selectHour(i));
        cc.addView(chart, lpm(MATCH, dp(170), 0, 14, 0, 0));
        LinearLayout legend = row();
        legend.addView(dot(MOB, 8));
        TextView l1 = tv("Mobile", 12, MUTED, 0);
        l1.setPadding(dp(6), 0, dp(16), 0);
        legend.addView(l1);
        legend.addView(dot(WIFI, 8));
        TextView l2 = tv("Wi-Fi", 12, MUTED, 0);
        l2.setPadding(dp(6), 0, 0, 0);
        legend.addView(l2);
        cc.addView(legend, lpm(WRAP, WRAP, 0, 10, 0, 0));

        LinearLayout dc = card(c);
        dc.addView(label("HEURE SÉLECTIONNÉE"));
        histCaption = tv("", 17, TXT, 1);
        histCaption.setPadding(0, dp(8), 0, dp(4));
        dc.addView(histCaption);
        histDetail = tv("Touche une barre du graphique pour voir quelles apps ont consommé.", 13, MUTED, 0);
        dc.addView(histDetail);

        c.addView(ghost("Exporter en CSV (dossier Téléchargements)", v -> exportCsv()),
                lpm(MATCH, WRAP, 0, 4, 0, 0));
        return scroll(c);
    }

    // ---- Page Applications

    private ScrollView buildAppsPage() {
        LinearLayout c = pageBox();
        c.addView(title("Applications", "Qui consomme quoi"));

        c.addView(segment(PERIODS, periodTabs, i -> {
            period = i;
            styleSeg(periodTabs, period);
            loadTotals();
        }), lpm(MATCH, WRAP, 0, 0, 0, 8));
        c.addView(segment(FILTERS, filterTabs, i -> {
            filter = i;
            styleSeg(filterTabs, filter);
            renderApps();
        }), lpm(MATCH, WRAP, 0, 0, 0, 12));
        styleSeg(periodTabs, period);
        styleSeg(filterTabs, filter);

        LinearLayout sum = card(c);
        appsLabel = label("TOTAL");
        sum.addView(appsLabel);
        appsTotal = tv("—", 32, TXT, 2);
        appsTotal.setPadding(0, dp(6), 0, dp(6));
        sum.addView(appsTotal);
        LinearLayout lg = row();
        lg.addView(dot(MOB, 8));
        appsMob = tv("Mobile —", 13, TXT, 0);
        appsMob.setPadding(dp(6), 0, dp(18), 0);
        lg.addView(appsMob);
        lg.addView(dot(WIFI, 8));
        appsWifi = tv("Wi-Fi —", 13, TXT, 0);
        appsWifi.setPadding(dp(6), 0, 0, 0);
        lg.addView(appsWifi);
        sum.addView(lg);

        LinearLayout list = card(c);
        list.addView(label("PAR APPLICATION  ·  TOUCHE POUR AGIR"));
        totalsBox = col();
        list.addView(totalsBox);
        return scroll(c);
    }

    // ---- Page Réglages

    private ScrollView buildSettingsPage() {
        LinearLayout c = pageBox();
        c.addView(title("Réglages", "Surveillance, alertes et forfait"));

        LinearLayout s1 = card(c);
        s1.addView(label("SURVEILLANCE"));

        swMonitor = makeSwitch();
        swMonitor.setOnCheckedChangeListener((CompoundButton b, boolean on) -> {
            if (updating) return;
            prefs.edit().putBoolean("enabled", on).apply();
            if (on) {
                if (Stats.hasAccess(this)) startMonitor();
            } else {
                stopMonitor();
            }
            refreshUi(Stats.hasAccess(this));
        });
        s1.addView(settingRow("Surveillance en arrière-plan",
                "Notification permanente, même application fermée", swMonitor));
        s1.addView(divider());

        swAwake = makeSwitch();
        swAwake.setOnCheckedChangeListener((CompoundButton b, boolean on) -> {
            if (updating) return;
            prefs.edit().putBoolean("keep_awake", on).apply();
        });
        s1.addView(settingRow("Rester actif écran éteint",
                "Plus fiable, mais consomme un peu plus de batterie", swAwake));
        s1.addView(divider());

        battRow = settingRow("Autoriser en arrière-plan",
                "Empêche Android de couper la surveillance", tv("›", 22, MUTED, 0));
        battRow.setOnClickListener(v -> {
            try {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }
        });
        s1.addView(battRow);

        LinearLayout s2 = card(c);
        s2.addView(label("ALERTE DE FUITE"));
        TextView at = tv("Prévenir quand une application dépasse ce volume en 30 secondes",
                13, MUTED, 0);
        at.setPadding(0, dp(8), 0, dp(10));
        s2.addView(at);
        s2.addView(segment(THR_NAMES, thrTabs, i -> {
            prefs.edit().putInt("thr_mb", THR[i]).apply();
            refreshUi(Stats.hasAccess(this));
        }));

        LinearLayout s3 = card(c);
        s3.addView(label("FORFAIT MOBILE"));
        planSetting = tv("", 13, MUTED, 0);
        LinearLayout planRow = settingRow("Forfait mensuel", null, tv("›", 22, MUTED, 0));
        ((LinearLayout) planRow.getChildAt(0)).addView(planSetting);
        planRow.setOnClickListener(v -> showPlanDialog());
        s3.addView(planRow);

        LinearLayout s4 = card(c);
        s4.addView(label("DONNÉES"));
        LinearLayout exp = settingRow("Exporter en CSV",
                "Applications et historique horaire, dans Téléchargements", tv("›", 22, MUTED, 0));
        exp.setOnClickListener(v -> exportCsv());
        s4.addView(exp);
        s4.addView(divider());
        s4.addView(settingRow("Widget écran d'accueil",
                "Appui long sur l'écran d'accueil, puis Widgets, puis DataWatch", null));

        TextView foot = tv("DataWatch 2.0", 11, MUTED, 0);
        foot.setGravity(Gravity.CENTER);
        foot.setPadding(0, dp(8), 0, 0);
        c.addView(foot);
        return scroll(c);
    }

    // ------------------------------------------------------------ État de l'interface

    private void refreshUi(boolean access) {
        boolean enabled = prefs.getBoolean("enabled", true);
        permCard.setVisibility(access ? View.GONE : View.VISIBLE);

        if (!access) {
            statusPill.setText("●  Autorisation nécessaire");
            statusPill.setTextColor(ORANGE);
            statusPill.setBackground(rounded(0x33FFA14A, 20));
        } else if (enabled) {
            statusPill.setText("●  Active");
            statusPill.setTextColor(GREEN);
            statusPill.setBackground(rounded(0x333DD68C, 20));
        } else {
            statusPill.setText("●  Arrêtée");
            statusPill.setTextColor(MUTED);
            statusPill.setBackground(rounded(0x338795A8, 20));
        }

        updating = true;
        swMonitor.setChecked(enabled);
        swAwake.setChecked(prefs.getBoolean("keep_awake", false));
        updating = false;
        swMonitor.setEnabled(access);

        int thr = prefs.getInt("thr_mb", 3);
        int sel = 1;
        for (int i = 0; i < THR.length; i++) if (THR[i] == thr) sel = i;
        styleSeg(thrTabs, sel);

        float gb = prefs.getFloat("plan_gb", 0f);
        int day = prefs.getInt("plan_day", 1);
        planSetting.setText(gb > 0
                ? Stats.fmtGb(gb) + "  ·  renouvellement le " + day + " du mois"
                : "Non défini");

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        battRow.setVisibility(pm.isIgnoringBatteryOptimizations(getPackageName())
                ? View.GONE : View.VISIBLE);
        refreshFirewallUi();
    }

    // ------------------------------------------------------------ En direct

    private void renderLive(String log) {
        liveBox.removeAllViews();
        int count = 0;
        for (String line : log.split("\n")) {
            String[] p = line.split("\t");
            if (p.length < 5) continue;
            if (count >= 10) break;
            final int uid;
            long bytes;
            try {
                uid = Integer.parseInt(p[1]);
                bytes = Long.parseLong(p[3]);
            } catch (Exception e) {
                continue;
            }
            final String name = p[2];
            boolean mobile = p[4].equals("M");

            LinearLayout item = row();
            item.setPadding(0, dp(7), 0, dp(7));
            ImageView ic = new ImageView(this);
            ic.setImageDrawable(Stats.icon(this, uid));
            item.addView(ic, lp(dp(32), dp(32)));

            LinearLayout mid = col();
            mid.addView(oneLine(tv(name, 14, TXT, 1)));
            mid.addView(tv(p[0] + "  ·  " + (mobile ? "Données mobiles" : "Wi-Fi"), 11, MUTED, 0));
            item.addView(mid, lpm(0, WRAP, 12, 0, 0, 0));
            ((LinearLayout.LayoutParams) mid.getLayoutParams()).weight = 1f;

            item.addView(tv("+" + Stats.fmt(bytes), 14, mobile ? MOB : WIFI, 1));
            item.setOnClickListener(v -> showApp(uid, name));
            liveBox.addView(item);
            count++;
        }
        if (count == 0) {
            liveBox.addView(tv("Aucune activité enregistrée pour l'instant.", 13, MUTED, 0));
        }
    }

    private void loadToday() {
        ex.execute(() -> {
            Map<Integer, long[]> m = Stats.query(nsm, Stats.startOfDay(), System.currentTimeMillis() + 60000);
            long mob = 0, wifi = 0;
            for (long[] v : m.values()) {
                mob += Stats.mob(v);
                wifi += Stats.wifi(v);
            }
            final long fm = mob, fw = wifi;
            handler.post(() -> {
                todayMobView.setText(Stats.fmt(fm));
                todayWifiView.setText(Stats.fmt(fw));
            });
        });
    }

    // ------------------------------------------------------------ Forfait

    private void loadPlan() {
        final float gb = prefs.getFloat("plan_gb", 0f);
        final int day = prefs.getInt("plan_day", 1);
        if (gb <= 0 || !Stats.hasAccess(this)) {
            renderPlan(0, gb, day);
            return;
        }
        ex.execute(() -> {
            long now = System.currentTimeMillis();
            final long used = Stats.deviceTotal(nsm, ConnectivityManager.TYPE_MOBILE,
                    Stats.cycleStart(day), now + 60000);
            handler.post(() -> renderPlan(used, gb, day));
        });
    }

    private void renderPlan(long used, float gb, int day) {
        if (gb <= 0) {
            planValue.setText("Non défini");
            planCaption.setText("Indique ton forfait pour suivre ta consommation et recevoir une alerte à 80 %.");
            planTrack.setVisibility(View.GONE);
            planBtn.setVisibility(View.VISIBLE);
            return;
        }
        planBtn.setVisibility(View.GONE);
        planTrack.setVisibility(View.VISIBLE);
        double limit = gb * 1024.0 * 1024.0 * 1024.0;
        double pct = used / limit;
        planValue.setText(Stats.fmt(used) + "  /  " + Stats.fmtGb(gb));
        planFill.setBackgroundColor(pct >= 1 ? RED : pct >= 0.8 ? ORANGE : GREEN);
        float f = (float) Math.min(1.0, pct);
        planFill.setLayoutParams(new LinearLayout.LayoutParams(0, MATCH, Math.max(f, 0.001f)));
        planRest.setLayoutParams(new LinearLayout.LayoutParams(0, MATCH, Math.max(1f - f, 0.001f)));
        long left = Math.max(0, (long) limit - used);
        long days = (long) Math.ceil((Stats.cycleEnd(day) - System.currentTimeMillis()) / 86400000.0);
        planCaption.setText((int) (pct * 100) + " % utilisé  ·  reste " + Stats.fmt(left)
                + "  ·  renouvellement dans " + days + " j");
    }

    private void showPlanDialog() {
        LinearLayout box = col();
        box.setPadding(dp(24), dp(8), dp(24), 0);
        final EditText gb = new EditText(this);
        gb.setHint("Forfait mensuel en Go (ex. 10)");
        gb.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        float cur = prefs.getFloat("plan_gb", 0f);
        if (cur > 0) gb.setText(cur == (int) cur ? String.valueOf((int) cur) : String.valueOf(cur));
        final EditText day = new EditText(this);
        day.setHint("Jour de renouvellement (1 à 28)");
        day.setInputType(InputType.TYPE_CLASS_NUMBER);
        day.setText(String.valueOf(prefs.getInt("plan_day", 1)));
        box.addView(gb);
        box.addView(day);

        new AlertDialog.Builder(this)
                .setTitle("Forfait mobile")
                .setView(box)
                .setPositiveButton("Enregistrer", (d, w) -> {
                    try {
                        float v = Float.parseFloat(gb.getText().toString().trim().replace(',', '.'));
                        int dd = Integer.parseInt(day.getText().toString().trim());
                        dd = Math.max(1, Math.min(28, dd));
                        prefs.edit().putFloat("plan_gb", v).putInt("plan_day", dd).apply();
                    } catch (Exception e) {
                        toast("Valeur invalide");
                    }
                    refreshUi(Stats.hasAccess(this));
                    loadPlan();
                })
                .setNeutralButton("Désactiver", (d, w) -> {
                    prefs.edit().putFloat("plan_gb", 0f).apply();
                    refreshUi(Stats.hasAccess(this));
                    loadPlan();
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    // ------------------------------------------------------------ Historique

    private long[][] hourly(long h0) {
        long[] m = new long[24], w = new long[24];
        for (int i = 0; i < 24; i++) {
            long s = h0 - (23L - i) * 3600000L;
            long e = s + 3600000L;
            m[i] = Stats.deviceTotal(nsm, ConnectivityManager.TYPE_MOBILE, s, e);
            w[i] = Stats.deviceTotal(nsm, ConnectivityManager.TYPE_WIFI, s, e);
        }
        return new long[][]{m, w};
    }

    private void loadHistory() {
        if (!Stats.hasAccess(this)) return;
        ex.execute(() -> {
            long now = System.currentTimeMillis();
            final long h0 = Stats.hourStart(now);
            final long[][] hh = hourly(h0);
            final String[] lab = new String[24];
            Calendar cal = Calendar.getInstance();
            for (int i = 0; i < 24; i++) {
                cal.setTimeInMillis(h0 - (23L - i) * 3600000L);
                lab[i] = String.format(Locale.US, "%02dh", cal.get(Calendar.HOUR_OF_DAY));
            }
            handler.post(() -> {
                histMob = hh[0];
                histWifi = hh[1];
                histH0 = h0;
                chart.setData(hh[0], hh[1], lab);
                long tot = 0, peak = -1;
                int pi = 23;
                for (int i = 0; i < 24; i++) {
                    long t = hh[0][i] + hh[1][i];
                    tot += t;
                    if (t > peak) {
                        peak = t;
                        pi = i;
                    }
                }
                histSummary.setText(Stats.fmt(tot));
                histPeak.setText(peak > 0 ? "Pic à " + lab[pi] + "  ·  " + Stats.fmt(peak)
                        : "Aucune donnée");
                selHour = pi;
                chart.setSelected(pi);
                selectHour(pi);
            });
        });
    }

    private void selectHour(final int i) {
        selHour = i;
        final int token = ++selToken;
        final long s = histH0 - (23L - i) * 3600000L;
        final long e = s + 3600000L;
        SimpleDateFormat hf = new SimpleDateFormat("HH:mm", Locale.US);
        histCaption.setText(hf.format(new Date(s)) + " – " + hf.format(new Date(e))
                + "  ·  " + Stats.fmt(histMob[i] + histWifi[i]));
        final String head = "Mobile " + Stats.fmt(histMob[i]) + "  ·  Wi-Fi " + Stats.fmt(histWifi[i]);
        histDetail.setText(head + "\n\nChargement des applications…");
        ex.execute(() -> {
            Map<Integer, long[]> m = Stats.query(nsm, s, e);
            List<Row> rows = new ArrayList<>();
            for (Map.Entry<Integer, long[]> en : m.entrySet()) {
                Row r = new Row();
                r.uid = en.getKey();
                r.v = en.getValue();
                if (r.total() <= 0) continue;
                r.name = Stats.label(this, r.uid);
                rows.add(r);
            }
            Collections.sort(rows, (a, b) -> Long.compare(b.total(), a.total()));
            StringBuilder sb = new StringBuilder(head).append("\n");
            if (rows.isEmpty()) {
                sb.append("\nAucune application n'a utilisé de données sur cette heure.");
            } else {
                sb.append("\n");
                for (int k = 0; k < rows.size() && k < 5; k++) {
                    sb.append("•  ").append(rows.get(k).name).append("  —  ")
                            .append(Stats.fmt(rows.get(k).total())).append("\n");
                }
            }
            final String text = sb.toString().trim();
            handler.post(() -> {
                if (token == selToken) histDetail.setText(text);
            });
        });
    }

    // ------------------------------------------------------------ Applications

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
        ex.execute(() -> {
            Map<Integer, long[]> m = Stats.query(nsm, start, end);
            final List<Row> rows = new ArrayList<>();
            for (Map.Entry<Integer, long[]> e : m.entrySet()) {
                Row r = new Row();
                r.uid = e.getKey();
                r.v = e.getValue();
                if (r.total() <= 0) continue;
                r.name = Stats.label(this, r.uid);
                rows.add(r);
            }
            Collections.sort(rows, (a, b) -> Long.compare(b.total(), a.total()));
            for (int i = 0; i < rows.size() && i < 60; i++) {
                rows.get(i).icon = Stats.icon(this, rows.get(i).uid);
            }
            handler.post(() -> {
                lastRows = rows;
                renderApps();
            });
        });
    }

    private long metric(Row r) {
        if (filter == 1) return Stats.mob(r.v);
        if (filter == 2) return Stats.wifi(r.v);
        return r.total();
    }

    private void renderApps() {
        List<Row> list = new ArrayList<>(lastRows);
        long mobAll = 0, wifiAll = 0;
        for (Row r : list) {
            mobAll += Stats.mob(r.v);
            wifiAll += Stats.wifi(r.v);
        }
        Collections.sort(list, (a, b) -> Long.compare(metric(b), metric(a)));

        appsLabel.setText("TOTAL  ·  " + PERIODS[period].toUpperCase(Locale.getDefault()));
        appsTotal.setText(Stats.fmt(filter == 1 ? mobAll : filter == 2 ? wifiAll : mobAll + wifiAll));
        appsMob.setText("Mobile " + Stats.fmt(mobAll));
        appsWifi.setText("Wi-Fi " + Stats.fmt(wifiAll));

        totalsBox.removeAllViews();
        if (list.isEmpty() || metric(list.get(0)) <= 0) {
            totalsBox.addView(tv("Aucune donnée pour cette période.", 13, MUTED, 0));
            return;
        }
        long max = metric(list.get(0));
        int shown = 0;
        for (Row r : list) {
            if (metric(r) <= 0 || shown >= 60) break;
            totalsBox.addView(appRow(r, max));
            shown++;
        }
    }

    private View appRow(final Row r, long max) {
        LinearLayout item = row();
        item.setPadding(0, dp(10), 0, dp(10));

        ImageView ic = new ImageView(this);
        if (r.icon != null) ic.setImageDrawable(r.icon);
        item.addView(ic, lp(dp(42), dp(42)));

        LinearLayout colr = col();
        LinearLayout top = row();
        String pk = Stats.pkg(this, r.uid);
        boolean isBlockedApp = pk != null && blockedSet().contains(pk);
        top.addView(oneLine(tv((isBlockedApp ? "⛔ " : "") + r.name, 15, TXT, 1)),
                new LinearLayout.LayoutParams(0, WRAP, 1f));
        long metric = metric(r);
        top.addView(tv(Stats.fmt(metric), 15, TXT, 1));
        colr.addView(top);

        long mobPart = filter == 2 ? 0 : Stats.mob(r.v);
        long wifiPart = filter == 1 ? 0 : Stats.wifi(r.v);
        LinearLayout track = row();
        track.setBackground(rounded(TRACK, 3));
        track.setClipToOutline(true);
        track.addView(block(MOB), new LinearLayout.LayoutParams(0, MATCH, (float) mobPart));
        track.addView(block(WIFI), new LinearLayout.LayoutParams(0, MATCH, (float) wifiPart));
        track.addView(new View(this), new LinearLayout.LayoutParams(0, MATCH,
                (float) Math.max(0, max - metric)));
        colr.addView(track, lpm(MATCH, dp(6), 0, 5, 0, 4));

        colr.addView(tv("Mobile " + Stats.fmt(Stats.mob(r.v)) + "  ·  Wi-Fi "
                + Stats.fmt(Stats.wifi(r.v)), 12, MUTED, 0));
        boolean sneaky = r.total() >= 5L * 1024 * 1024 && Stats.bg(r.v) * 10 >= r.total() * 7;
        colr.addView(tv((sneaky ? "⚠ " : "") + "Premier plan " + Stats.fmt(Stats.fg(r.v))
                        + "  ·  Arrière-plan " + Stats.fmt(Stats.bg(r.v)),
                12, sneaky ? ORANGE : MUTED, sneaky ? 1 : 0));

        item.addView(colr, lpm(0, WRAP, 12, 0, 0, 0));
        ((LinearLayout.LayoutParams) colr.getLayoutParams()).weight = 1f;
        item.setOnClickListener(v -> showApp(r.uid, r.name));
        return item;
    }

    // ------------------------------------------------------------ Agir sur une app

    private void showApp(final int uid, String name) {
        Row row = null;
        for (Row r : lastRows) {
            if (r.uid == uid) {
                row = r;
                break;
            }
        }
        StringBuilder m = new StringBuilder();
        if (row != null) {
            m.append("Total ").append(PERIODS[period].toLowerCase(Locale.getDefault()))
                    .append(" : ").append(Stats.fmt(row.total())).append("\n\n");
            m.append("Mobile : ").append(Stats.fmt(Stats.mob(row.v))).append("\n")
                    .append("   premier plan ").append(Stats.fmt(row.v[0]))
                    .append("  ·  arrière-plan ").append(Stats.fmt(row.v[1])).append("\n\n");
            m.append("Wi-Fi : ").append(Stats.fmt(Stats.wifi(row.v))).append("\n")
                    .append("   premier plan ").append(Stats.fmt(row.v[2]))
                    .append("  ·  arrière-plan ").append(Stats.fmt(row.v[3])).append("\n\n");
        }
        m.append("Pour la couper : « Forcer l'arrêt », ou « Données mobiles et Wi-Fi » "
                + "pour lui interdire les données en arrière-plan.");

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(name)
                .setMessage(m.toString())
                .setNegativeButton("Fermer", null);
        final String pkg = Stats.pkg(this, uid);
        if (pkg != null) {
            final boolean isBlocked = blockedSet().contains(pkg);
            b.setNeutralButton(isBlocked ? "Débloquer internet" : "Bloquer internet",
                    (d, w) -> setBlocked(pkg, !isBlocked));
            b.setPositiveButton("Ouvrir les paramètres", (d, w) -> {
                try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + pkg)));
                } catch (Exception ignored) {
                }
            });
        }
        b.show();
    }


    // ------------------------------------------------------------ Pare-feu

    private static final int REQ_VPN = 77;

    private static class FwApp {
        String pkg, name;
        Drawable icon;
        long usage;
    }

    private volatile List<FwApp> fwApps = new ArrayList<>();
    private TextView fwStatus;
    private Switch swFirewall;
    private EditText fwSearch;
    private LinearLayout fwList, fwAttempts;
    private int lastFwVersion = -1;
    private long lastFwRender = 0;

    private Set<String> blockedSet() {
        return new HashSet<>(prefs.getStringSet("blocked_pkgs", new HashSet<String>()));
    }

    private ScrollView buildFirewallPage() {
        LinearLayout c = pageBox();
        c.addView(title("Pare-feu", "Bloque internet application par application"));

        LinearLayout card1 = card(c);
        swFirewall = makeSwitch();
        swFirewall.setOnCheckedChangeListener((CompoundButton cb, boolean on) -> {
            if (updating) return;
            setFirewall(on);
        });
        LinearLayout swRow = settingRow("Pare-feu actif", null, swFirewall);
        fwStatus = tv("", 12, MUTED, 0);
        ((LinearLayout) swRow.getChildAt(0)).addView(fwStatus);
        card1.addView(swRow);
        TextView info = tv("Les applications cochées perdent tout accès à internet (Wi-Fi et données "
                + "mobiles). Les autres ne sont pas touchées et rien ne passe par un serveur extérieur. "
                + "Android affiche une icône de clé tant que le pare-feu est actif.", 12, MUTED, 0);
        info.setPadding(0, dp(6), 0, 0);
        card1.addView(info);

        LinearLayout card2 = card(c);
        card2.addView(label("APPLICATIONS À BLOQUER"));
        fwSearch = new EditText(this);
        fwSearch.setHint("Rechercher une application");
        fwSearch.setHintTextColor(MUTED);
        fwSearch.setTextColor(TXT);
        fwSearch.setTextSize(14);
        fwSearch.setSingleLine(true);
        fwSearch.setBackground(rounded(TRACK, 12));
        fwSearch.setPadding(dp(14), dp(10), dp(14), dp(10));
        fwSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence cs, int st, int cnt, int aft) {
            }

            @Override
            public void onTextChanged(CharSequence cs, int st, int bef, int cnt) {
                renderFirewallApps();
            }

            @Override
            public void afterTextChanged(Editable e) {
            }
        });
        card2.addView(fwSearch, lpm(MATCH, WRAP, 0, 10, 0, 6));
        fwList = col();
        card2.addView(fwList);

        LinearLayout card3 = card(c);
        card3.addView(label("TENTATIVES BLOQUÉES"));
        TextView ti = tv("Ce que les applications bloquées ont essayé de joindre (sites ou serveurs).",
                12, MUTED, 0);
        ti.setPadding(0, dp(6), 0, dp(6));
        card3.addView(ti);
        fwAttempts = col();
        card3.addView(fwAttempts);
        card3.addView(ghost("Effacer la liste", v -> {
            FirewallService.clear();
            lastFwVersion = -1;
        }), lpm(MATCH, WRAP, 0, 8, 0, 0));
        return scroll(c);
    }

    private void refreshFirewallUi() {
        if (swFirewall == null) return;
        boolean en = prefs.getBoolean("fw_enabled", false);
        int n = blockedSet().size();
        updating = true;
        swFirewall.setChecked(en);
        updating = false;
        if (en && FirewallService.active) {
            fwStatus.setText("● Actif  ·  " + n + (n > 1 ? " applications bloquées" : " application bloquée"));
            fwStatus.setTextColor(GREEN);
        } else if (en) {
            fwStatus.setText("Démarrage…");
            fwStatus.setTextColor(ORANGE);
        } else {
            fwStatus.setText(n > 0 ? "Inactif  ·  " + n + " application(s) choisie(s)" : "Inactif");
            fwStatus.setTextColor(MUTED);
        }
    }

    private void applyFirewall() {
        try {
            startService(new Intent(this, FirewallService.class));
        } catch (Exception e) {
            toast("Impossible de démarrer le pare-feu");
        }
    }

    private void setFirewall(boolean on) {
        if (on) {
            if (blockedSet().isEmpty()) {
                toast("Choisis d'abord les applications à bloquer");
                refreshFirewallUi();
                return;
            }
            Intent i = VpnService.prepare(this);
            if (i != null) {
                startActivityForResult(i, REQ_VPN);
                return;
            }
            prefs.edit().putBoolean("fw_enabled", true).apply();
        } else {
            prefs.edit().putBoolean("fw_enabled", false).apply();
        }
        applyFirewall();
        refreshFirewallUi();
    }

    private void setBlocked(String pkg, boolean on) {
        Set<String> s = blockedSet();
        if (on) s.add(pkg);
        else s.remove(pkg);
        prefs.edit().putStringSet("blocked_pkgs", s).apply();
        if (s.isEmpty()) {
            prefs.edit().putBoolean("fw_enabled", false).apply();
            applyFirewall();
        } else if (!prefs.getBoolean("fw_enabled", false)) {
            setFirewall(true);
        } else {
            applyFirewall();
        }
        refreshFirewallUi();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) {
                prefs.edit().putBoolean("fw_enabled", true).apply();
                applyFirewall();
            } else {
                toast("Autorisation VPN refusée : le pare-feu reste inactif");
            }
            refreshFirewallUi();
        }
    }

    private void loadFirewallApps() {
        ex.execute(() -> {
            PackageManager pm = getPackageManager();
            Map<Integer, Long> usage = new HashMap<>();
            for (Row r : lastRows) usage.put(r.uid, r.total());

            List<FwApp> res = new ArrayList<>();
            for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
                if (ai.packageName.equals(getPackageName())) continue;
                boolean sys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
                if (sys) continue;
                if (pm.checkPermission(Manifest.permission.INTERNET, ai.packageName)
                        != PackageManager.PERMISSION_GRANTED) continue;
                FwApp a = new FwApp();
                a.pkg = ai.packageName;
                a.name = pm.getApplicationLabel(ai).toString();
                a.icon = pm.getApplicationIcon(ai);
                Long u = usage.get(ai.uid);
                a.usage = u == null ? 0 : u;
                res.add(a);
            }
            Collections.sort(res, (x, y) -> {
                if (x.usage != y.usage) return Long.compare(y.usage, x.usage);
                return x.name.compareToIgnoreCase(y.name);
            });
            handler.post(() -> {
                fwApps = res;
                renderFirewallApps();
            });
        });
    }

    private void renderFirewallApps() {
        String q = fwSearch.getText().toString().trim().toLowerCase(Locale.getDefault());
        Set<String> blocked = blockedSet();
        fwList.removeAllViews();
        int shown = 0;
        for (final FwApp a : fwApps) {
            if (shown >= 150) break;
            if (!q.isEmpty() && !a.name.toLowerCase(Locale.getDefault()).contains(q)) continue;

            LinearLayout item = row();
            item.setPadding(0, dp(8), 0, dp(8));
            ImageView ic = new ImageView(this);
            ic.setImageDrawable(a.icon);
            item.addView(ic, lp(dp(38), dp(38)));

            LinearLayout mid = col();
            mid.addView(oneLine(tv(a.name, 14, TXT, 1)));
            mid.addView(tv(a.usage > 0 ? PERIODS[period] + " : " + Stats.fmt(a.usage)
                    : "Aucune donnée", 11, MUTED, 0));
            item.addView(mid, lpm(0, WRAP, 12, 0, 12, 0));
            ((LinearLayout.LayoutParams) mid.getLayoutParams()).weight = 1f;

            Switch sw = makeSwitch();
            sw.setChecked(blocked.contains(a.pkg));
            sw.setOnCheckedChangeListener((CompoundButton cb, boolean on) -> setBlocked(a.pkg, on));
            item.addView(sw);
            fwList.addView(item);
            shown++;
        }
        if (shown == 0) {
            fwList.addView(tv("Aucune application trouvée.", 13, MUTED, 0));
        }
    }

    private void renderAttempts() {
        List<FirewallService.Attempt> list = FirewallService.snapshot();
        fwAttempts.removeAllViews();
        if (list.isEmpty()) {
            fwAttempts.addView(tv("Rien pour l'instant. Bloque une application : tu verras ici "
                    + "les serveurs qu'elle essaie de contacter.", 13, MUTED, 0));
            return;
        }
        SimpleDateFormat tf = new SimpleDateFormat("HH:mm:ss", Locale.US);
        int n = 0;
        for (FirewallService.Attempt a : list) {
            if (n++ >= 40) break;
            LinearLayout item = row();
            item.setPadding(0, dp(7), 0, dp(7));
            ImageView ic = new ImageView(this);
            if (a.uid >= 0) ic.setImageDrawable(Stats.icon(this, a.uid));
            item.addView(ic, lp(dp(28), dp(28)));

            LinearLayout mid = col();
            mid.addView(oneLine(tv(a.target, 13, TXT, 1)));
            mid.addView(oneLine(tv(a.label + "  ·  " + tf.format(new Date(a.last)), 11, MUTED, 0)));
            item.addView(mid, lpm(0, WRAP, 12, 0, 8, 0));
            ((LinearLayout.LayoutParams) mid.getLayoutParams()).weight = 1f;

            item.addView(tv("×" + a.count, 13, ORANGE, 1));
            fwAttempts.addView(item);
        }
    }

    // ------------------------------------------------------------ Export CSV

    private void exportCsv() {
        if (!Stats.hasAccess(this)) {
            toast("Autorise d'abord l'accès à l'usage");
            return;
        }
        final long start = periodStart();
        final String per = PERIODS[period];
        toast("Export en cours…");
        ex.execute(() -> {
            try {
                long now = System.currentTimeMillis();
                Map<Integer, long[]> m = Stats.query(nsm, start, now + 60000);
                List<Row> rows = new ArrayList<>();
                for (Map.Entry<Integer, long[]> e : m.entrySet()) {
                    Row r = new Row();
                    r.uid = e.getKey();
                    r.v = e.getValue();
                    if (r.total() <= 0) continue;
                    r.name = Stats.label(this, r.uid);
                    rows.add(r);
                }
                Collections.sort(rows, (a, b) -> Long.compare(b.total(), a.total()));

                StringBuilder sb = new StringBuilder();
                sb.append("Période;").append(per).append("\n");
                sb.append("Application;Mobile (octets);Wi-Fi (octets);Premier plan (octets);"
                        + "Arrière-plan (octets);Total (octets)\n");
                for (Row r : rows) {
                    sb.append('"').append(r.name.replace("\"", "\"\"")).append("\";")
                            .append(Stats.mob(r.v)).append(';').append(Stats.wifi(r.v)).append(';')
                            .append(Stats.fg(r.v)).append(';').append(Stats.bg(r.v)).append(';')
                            .append(r.total()).append('\n');
                }
                sb.append("\nHeure;Mobile (octets);Wi-Fi (octets)\n");
                long h0 = Stats.hourStart(now);
                long[][] hh = hourly(h0);
                SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
                for (int i = 0; i < 24; i++) {
                    sb.append(f.format(new Date(h0 - (23L - i) * 3600000L))).append(';')
                            .append(hh[0][i]).append(';').append(hh[1][i]).append('\n');
                }

                final String name = "DataWatch-"
                        + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date()) + ".csv";
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/csv");
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) throw new Exception("uri");
                OutputStream os = getContentResolver().openOutputStream(uri);
                if (os == null) throw new Exception("stream");
                os.write(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
                os.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                os.close();
                handler.post(() -> toast("Exporté : Téléchargements/" + name));
            } catch (Exception e) {
                handler.post(() -> toast("Export impossible"));
            }
        });
    }
}
