package com.datawatch.app;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pare-feu local : seules les applications bloquées passent par ce VPN, et leurs paquets sont
 * simplement abandonnés (aucun accès à internet). Les autres applications ne sont pas touchées.
 * On note au passage ce que chaque application bloquée a essayé de joindre.
 */
public class FirewallService extends VpnService {

    static final String ACTION_STOP = "com.datawatch.app.FW_STOP";
    static volatile boolean active = false;
    static volatile int version = 0;

    static class Attempt {
        long last;
        int uid;
        String label;
        String target;
        int count;
    }

    private static final Object LOCK = new Object();
    private static final LinkedList<Attempt> ATTEMPTS = new LinkedList<>();
    private static final Map<String, Attempt> INDEX = new HashMap<>();

    static List<Attempt> snapshot() {
        synchronized (LOCK) {
            return new ArrayList<>(ATTEMPTS);
        }
    }

    static void clear() {
        synchronized (LOCK) {
            ATTEMPTS.clear();
            INDEX.clear();
            version++;
        }
    }

    private ParcelFileDescriptor tun;
    private Thread worker;
    private volatile boolean running = false;
    private ConnectivityManager cm;

    @Override
    public void onCreate() {
        super.onCreate();
        cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        SharedPreferences sp = getSharedPreferences("dw", MODE_PRIVATE);
        boolean stop = intent != null && ACTION_STOP.equals(intent.getAction());
        if (stop || !sp.getBoolean("fw_enabled", false)) {
            stopTunnel();
            stopSelf();
            return START_NOT_STICKY;
        }
        startTunnel(sp);
        return START_STICKY;
    }

    @Override
    public void onRevoke() {
        getSharedPreferences("dw", MODE_PRIVATE).edit().putBoolean("fw_enabled", false).apply();
        stopTunnel();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        stopTunnel();
        super.onDestroy();
    }

    // ------------------------------------------------------------ Tunnel

    private void startTunnel(SharedPreferences sp) {
        stopTunnel();

        Set<String> blocked = new HashSet<>(sp.getStringSet("blocked_pkgs", new HashSet<String>()));
        Builder b = new Builder()
                .setSession("DataWatch")
                .addAddress("10.8.0.2", 32)
                .addAddress("fd00:8::2", 128)
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
                .setMtu(1500)
                .setBlocking(true);

        // Sécurité : sans application dans la liste, TOUT le téléphone passerait par le VPN.
        int n = 0;
        for (String pkg : blocked) {
            try {
                b.addAllowedApplication(pkg);
                n++;
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
        if (n == 0) {
            sp.edit().putBoolean("fw_enabled", false).apply();
            stopSelf();
            return;
        }

        try {
            tun = b.establish();
        } catch (Exception e) {
            tun = null;
        }
        if (tun == null) {
            sp.edit().putBoolean("fw_enabled", false).apply();
            stopSelf();
            return;
        }

        running = true;
        active = true;
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "dw-firewall");
        worker.start();
    }

    private void stopTunnel() {
        running = false;
        active = false;
        try {
            if (tun != null) tun.close();
        } catch (Exception ignored) {
        }
        tun = null;
        worker = null;
    }

    private void loop() {
        try (FileInputStream in = new FileInputStream(tun.getFileDescriptor())) {
            byte[] buf = new byte[32767];
            while (running) {
                int n = in.read(buf);
                if (n < 0) break;
                if (n > 0) {
                    try {
                        handle(buf, n);
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
        active = false;
    }

    // ------------------------------------------------------------ Analyse des paquets

    private void handle(byte[] p, int n) throws Exception {
        int ver = (p[0] >> 4) & 0xF;
        int proto, off;
        byte[] src, dst;
        if (ver == 4) {
            if (n < 20) return;
            off = (p[0] & 0xF) * 4;
            proto = p[9] & 0xFF;
            src = Arrays.copyOfRange(p, 12, 16);
            dst = Arrays.copyOfRange(p, 16, 20);
        } else if (ver == 6) {
            if (n < 40) return;
            off = 40;
            proto = p[6] & 0xFF;
            src = Arrays.copyOfRange(p, 8, 24);
            dst = Arrays.copyOfRange(p, 24, 40);
        } else {
            return;
        }
        if (proto != 6 && proto != 17) return;
        if (n < off + 8) return;

        int sport = ((p[off] & 0xFF) << 8) | (p[off + 1] & 0xFF);
        int dport = ((p[off + 2] & 0xFF) << 8) | (p[off + 3] & 0xFF);
        String dstText = InetAddress.getByAddress(dst).getHostAddress();

        String target;
        if (proto == 6) {
            if (n < off + 14) return;
            int flags = p[off + 13] & 0xFF;
            boolean syn = (flags & 0x02) != 0 && (flags & 0x10) == 0;
            if (!syn) return;
            target = dstText + ":" + dport + (dport == 443 ? "  (HTTPS)" : dport == 80 ? "  (HTTP)" : "");
        } else if (dport == 53) {
            String name = dnsName(p, off + 8, n);
            if (name == null) return;
            target = name;
        } else {
            target = "UDP " + dstText + ":" + dport + (dport == 443 ? "  (QUIC)" : "");
        }

        int uid = -1;
        try {
            uid = cm.getConnectionOwnerUid(proto,
                    new InetSocketAddress(InetAddress.getByAddress(src), sport),
                    new InetSocketAddress(InetAddress.getByAddress(dst), dport));
        } catch (Exception ignored) {
        }
        record(uid, target);
    }

    /** Nom demandé dans une requête DNS (début de la charge UDP = start). */
    private String dnsName(byte[] p, int start, int n) {
        if (start + 13 > n) return null;
        if ((p[start + 2] & 0x80) != 0) return null; // réponse, pas une question
        int i = start + 12;
        StringBuilder sb = new StringBuilder();
        while (i < n) {
            int len = p[i] & 0xFF;
            if (len == 0) break;
            if (len > 63 || i + 1 + len > n) return null;
            if (sb.length() > 0) sb.append('.');
            for (int k = 0; k < len; k++) sb.append((char) (p[i + 1 + k] & 0xFF));
            i += len + 1;
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private void record(int uid, String target) {
        long now = System.currentTimeMillis();
        String key = uid + "|" + target;
        synchronized (LOCK) {
            Attempt a = INDEX.get(key);
            if (a != null) {
                a.count++;
                a.last = now;
                ATTEMPTS.remove(a);
                ATTEMPTS.addFirst(a);
            } else {
                a = new Attempt();
                a.uid = uid;
                a.label = uid >= 0 ? Stats.label(this, uid) : "Application inconnue";
                a.target = target;
                a.count = 1;
                a.last = now;
                INDEX.put(key, a);
                ATTEMPTS.addFirst(a);
                while (ATTEMPTS.size() > 150) {
                    Attempt old = ATTEMPTS.removeLast();
                    INDEX.remove(old.uid + "|" + old.target);
                }
            }
            version++;
        }
    }
}
