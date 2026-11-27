package fr.maison.airpods;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.LocationManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Chercheur d'écouteurs Apple : écoute en continu les annonces Bluetooth Apple (fabricant 0x004C) de type 0x07
 * (« proximity pairing », envoyées par les AirPods et Beats) et transforme le signal en jeu du « chaud / froid ».
 *
 * Deux formes d'annonce :
 *  - 25 octets (près de l'iPhone propriétaire) : modèle, batteries écouteurs / boîtier ;
 *  - 17 octets (loin de leur iPhone) : chiffrée, rien de lisible.
 * L'adresse Bluetooth change toutes les ~15 min : on suit donc « le plus fort », ou une adresse touchée dans la liste.
 */
public class MainActivity extends Activity {
    static final int APPLE = 0x004C;
    static final long FORGET_MS = 8000;
    static final int BG_TOP = 0xFF1A1240, BG_BOTTOM = 0xFF07161F, CARD = 0x1FFFFFFF, MUTED = 0xFF9AA3C7;

    static class Dev {
        String mac, kind, extra = "";
        double ema = Double.NaN;
        long seen;
    }

    final Map<String, Dev> devs = new HashMap<>();
    final Handler ui = new Handler(Looper.getMainLooper());
    BluetoothLeScanner scanner;
    ToneGenerator tone;
    Vibrator vib;
    boolean sound = true, scanning;
    String locked;              // adresse suivie (null = la plus forte)

    RadarView radar;
    TextView status;
    LinearLayout list;
    TextView soundBtn, autoBtn;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        w.setStatusBarColor(BG_TOP);
        w.setNavigationBarColor(BG_BOTTOM);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(20), dp(20), dp(12));
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{BG_TOP, BG_BOTTOM}));

        TextView title = text("Trouve AirPods", 26, Color.WHITE);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        root.addView(title);
        status = text("Démarrage…", 14, MUTED);
        root.addView(status);

        radar = new RadarView(this);
        FrameLayout holder = new FrameLayout(this);
        holder.addView(radar, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, 0, 1.25f);
        rp.setMargins(0, dp(8), 0, dp(8));
        root.addView(holder, rp);

        LinearLayout row = new LinearLayout(this);
        soundBtn = pill("🔊  Son");
        soundBtn.setOnClickListener(v -> { sound = !sound; refreshButtons(); });
        autoBtn = pill("🎯  Le plus fort");
        autoBtn.setOnClickListener(v -> { locked = null; refreshButtons(); });
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, dp(48), 1);
        bp.setMargins(0, 0, dp(6), 0);
        row.addView(soundBtn, bp);
        LinearLayout.LayoutParams bp2 = new LinearLayout.LayoutParams(0, dp(48), 1);
        bp2.setMargins(dp(6), 0, 0, 0);
        row.addView(autoBtn, bp2);
        root.addView(row);

        TextView lt = text("ÉCOUTEURS CAPTÉS", 12, MUTED);
        lt.setLetterSpacing(0.12f);
        lt.setPadding(dp(4), dp(18), 0, dp(6));
        root.addView(lt);
        ScrollView sv = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView tip = text("Avancez lentement, téléphone à plat. Tournez-vous sur place : votre corps bloque le signal.",
                12, MUTED);
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(0, dp(8), 0, 0);
        root.addView(tip);
        setContentView(root);

        tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 80);
        vib = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        refreshButtons();
        ui.post(beeper);
        ui.post(refresher);
    }

    void refreshButtons() {
        style(soundBtn, sound);
        soundBtn.setText(sound ? "🔊  Son" : "🔇  Muet");
        style(autoBtn, locked == null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        start();
    }

    @Override
    protected void onPause() {
        super.onPause();
        stop();
    }

    void start() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, 1);
            status.setText("Autorisez la localisation (Android l'exige pour le Bluetooth)");
            return;
        }
        BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
        if (ad == null) { status.setText("Pas de Bluetooth sur ce téléphone"); return; }
        if (!ad.isEnabled()) {
            status.setText("Activez le Bluetooth");
            startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
            return;
        }
        LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        if (lm != null && !lm.isLocationEnabled()) {
            status.setText("Activez la localisation (Android l'exige pour le Bluetooth)");
            startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
            return;
        }
        if (scanning) return;
        scanner = ad.getBluetoothLeScanner();
        List<ScanFilter> f = Collections.singletonList(
                new ScanFilter.Builder().setManufacturerData(APPLE, new byte[0]).build());
        ScanSettings s = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        scanner.startScan(f, s, cb);
        scanning = true;
    }

    void stop() {
        if (scanning && scanner != null) {
            try { scanner.stopScan(cb); } catch (Exception ignored) { }
        }
        scanning = false;
    }

    @Override
    public void onRequestPermissionsResult(int rc, String[] p, int[] r) {
        start();
    }

    final ScanCallback cb = new ScanCallback() {
        @Override
        public void onScanResult(int type, ScanResult r) {
            if (r.getScanRecord() == null) return;
            byte[] md = r.getScanRecord().getManufacturerSpecificData(APPLE);
            if (md == null) return;
            // Messages Apple : suite de [type][longueur][valeur]
            for (int j = 0; j + 1 < md.length; ) {
                int at = md[j] & 0xFF, al = md[j + 1] & 0xFF;
                if (at == 0x07 && j + 2 + al <= md.length) {
                    seen(r.getDevice().getAddress(), r.getRssi(), md, j + 2, al);
                    return;
                }
                j += 2 + al;
            }
        }

        @Override
        public void onScanFailed(int code) {
            ui.post(() -> status.setText("Échec du scan (code " + code + "), relancez l'appli"));
            scanning = false;
        }
    };

    void seen(String mac, int rssi, byte[] md, int o, int len) {
        ui.post(() -> {
            Dev d = devs.get(mac);
            if (d == null) { d = new Dev(); d.mac = mac; devs.put(mac, d); }
            if (len == 0x11) {
                d.kind = "AirPods loin de leur iPhone";
            } else if (len >= 7) {
                d.kind = model((md[o + 1] & 0xFF) << 8 | (md[o + 2] & 0xFF));
                d.extra = "🎧 " + batt(md[o + 4] >> 4 & 0xF) + " · " + batt(md[o + 4] & 0xF)
                        + "   🔋 boîtier " + batt(md[o + 5] & 0xF);
            } else {
                d.kind = "Écouteurs Apple";
            }
            d.ema = Double.isNaN(d.ema) ? rssi : d.ema * 0.7 + rssi * 0.3;  // lisse les sauts du signal
            d.seen = SystemClock.elapsedRealtime();
        });
    }

    static String batt(int v) { return v == 0xF ? "?" : (v * 10) + " %"; }

    static String model(int m) {
        switch (m) {
            case 0x0220: return "AirPods";
            case 0x0F20: return "AirPods 2";
            case 0x1320: return "AirPods 3";
            case 0x1920: case 0x1B20: return "AirPods 4";
            case 0x0E20: return "AirPods Pro";
            case 0x1420: case 0x2420: return "AirPods Pro 2";
            case 0x0A20: case 0x1F20: return "AirPods Max";
            default: return "Écouteurs Apple";
        }
    }

    Dev target() {
        long now = SystemClock.elapsedRealtime();
        devs.values().removeIf(d -> now - d.seen > FORGET_MS);
        if (locked != null && devs.containsKey(locked)) return devs.get(locked);
        Dev best = null;
        for (Dev d : devs.values()) if (best == null || d.ema > best.ema) best = d;
        return best;
    }

    static int heat(double v) {
        return v >= -50 ? 0xFFFF4D5E : v >= -65 ? 0xFFFF9F43 : v >= -78 ? 0xFFFFD93D : 0xFF4DA3FF;
    }

    static String word(double v) {
        return v >= -50 ? "Brûlant !" : v >= -65 ? "Chaud" : v >= -78 ? "Tiède" : "Froid";
    }

    final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            Dev t = target();
            radar.set(t == null ? Double.NaN : t.ema, scanning);
            list.removeAllViews();
            List<Dev> all = new ArrayList<>(devs.values());
            all.sort((a, c) -> Double.compare(c.ema, a.ema));
            for (Dev d : all) list.addView(card(d, d == t));
            if (all.isEmpty()) {
                TextView e = text(scanning ? "Rien pour l'instant… promenez-vous dans la maison." : "", 14, MUTED);
                e.setPadding(dp(4), dp(8), 0, 0);
                list.addView(e);
            }
            if (locked != null && !devs.containsKey(locked)) {
                locked = null;  // l'adresse a tourné (~15 min) : retour au plus fort
                refreshButtons();
            }
            if (scanning) status.setText(locked != null ? "Suivi de " + locked : "J'écoute le Bluetooth autour de vous");
            ui.postDelayed(this, 300);
        }
    };

    View card(Dev d, boolean on) {
        LinearLayout c = new LinearLayout(this);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        bg.setColor(on ? 0x33FFFFFF : CARD);
        if (on) bg.setStroke(dp(2), heat(d.ema));
        c.setBackground(bg);
        View dot = new View(this);
        GradientDrawable dd = new GradientDrawable();
        dd.setShape(GradientDrawable.OVAL);
        dd.setColor(heat(d.ema));
        dot.setBackground(dd);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(dp(12), dp(12));
        dl.setMargins(0, 0, dp(12), 0);
        c.addView(dot, dl);
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(d.kind, 16, Color.WHITE);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        mid.addView(name);
        mid.addView(text(d.extra.isEmpty() ? d.mac : d.extra, 13, MUTED));
        c.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));
        TextView db = text(Math.round(d.ema) + " dBm", 15, heat(d.ema));
        db.setTypeface(Typeface.DEFAULT_BOLD);
        c.addView(db);
        c.setOnClickListener(v -> { locked = d.mac; refreshButtons(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 0, 0, dp(8));
        c.setLayoutParams(lp);
        return c;
    }

    // Bip (et vibration tout près) de plus en plus rapide quand on se rapproche
    final Runnable beeper = new Runnable() {
        @Override
        public void run() {
            Dev t = target();
            long delay = 1000;
            if (t != null) {
                double v = Math.max(-100, Math.min(-40, t.ema));
                delay = (long) (80 + (1 - (v + 100) / 60.0) * 1400);  // -40 dBm : 80 ms, -100 dBm : 1,5 s
                if (sound) tone.startTone(ToneGenerator.TONE_PROP_BEEP, 60);
                if (v >= -50 && vib != null) vib.vibrate(VibrationEffect.createOneShot(40, 120));
            }
            ui.postDelayed(this, delay);
        }
    };

    TextView pill(String s) {
        TextView t = text(s, 15, Color.WHITE);
        t.setGravity(Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    void style(TextView t, boolean on) {
        GradientDrawable g = on
                ? new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xFF6A3BEA, 0xFF14B8A6})
                : new GradientDrawable();
        if (!on) g.setColor(CARD);
        g.setCornerRadius(dp(24));
        t.setBackground(g);
        t.setTextColor(on ? Color.WHITE : MUTED);
    }

    TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacksAndMessages(null);
        tone.release();
    }
}
