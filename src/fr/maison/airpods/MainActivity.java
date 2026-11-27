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
import android.location.LocationManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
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
 *  - 25 octets (près de l'iPhone propriétaire) : modèle, batteries gauche / droite / boîtier, couvercle ;
 *  - 17 octets (loin de leur iPhone) : chiffrée, rien de lisible.
 * L'adresse Bluetooth change toutes les ~15 min : on suit donc « le plus fort » de la catégorie choisie,
 * ou une adresse précise touchée dans la liste.
 */
public class MainActivity extends Activity {
    static final int APPLE = 0x004C;
    static final long FORGET_MS = 8000;

    static class Dev {
        String mac, kind, extra = "";
        boolean away;
        double ema = Double.NaN;
        int raw;
        long seen;
    }

    final Map<String, Dev> devs = new HashMap<>();
    final Handler ui = new Handler(Looper.getMainLooper());
    BluetoothLeScanner scanner;
    ToneGenerator tone;
    boolean sound = true, scanning;
    String locked;              // adresse suivie (null = la plus forte)

    TextView big, status, hint;
    ProgressBar bar;
    LinearLayout list;
    Button soundBtn;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(24), dp(16), dp(16));
        root.setBackgroundColor(Color.rgb(18, 18, 22));

        TextView title = text("Trouve AirPods", 22, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);
        status = text("Démarrage…", 14, Color.LTGRAY);
        root.addView(status);

        big = text("—", 64, Color.WHITE);
        big.setGravity(Gravity.CENTER);
        big.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(big, new LinearLayout.LayoutParams(-1, -2));
        hint = text("", 18, Color.WHITE);
        hint.setGravity(Gravity.CENTER);
        root.addView(hint);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(60);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(28));
        lp.setMargins(0, dp(12), 0, dp(12));
        root.addView(bar, lp);

        LinearLayout row = new LinearLayout(this);
        soundBtn = new Button(this);
        soundBtn.setText("Son : oui");
        soundBtn.setOnClickListener(v -> { sound = !sound; soundBtn.setText(sound ? "Son : oui" : "Son : non"); });
        Button auto = new Button(this);
        auto.setText("Suivre le plus fort");
        auto.setOnClickListener(v -> locked = null);
        row.addView(soundBtn, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(auto, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(row);

        root.addView(text("Écouteurs Apple captés (touchez une ligne pour la suivre) :", 13, Color.GRAY));
        ScrollView sv = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(text("Astuce : téléphone à plat, avancez lentement, le chiffre monte (vers -40) quand on approche. "
                + "Tournez-vous sur place : votre corps bloque le signal dans la mauvaise direction.", 12, Color.GRAY));
        setContentView(root);

        tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 90);
        ui.post(beeper);
        ui.post(refresher);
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
            status.setText("Autorisez la localisation (obligatoire pour le Bluetooth sur Android).");
            return;
        }
        BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
        if (ad == null) { status.setText("Pas de Bluetooth sur ce téléphone."); return; }
        if (!ad.isEnabled()) {
            status.setText("Activez le Bluetooth.");
            startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
            return;
        }
        LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        if (lm != null && !lm.isLocationEnabled()) {
            status.setText("Activez la localisation (Android l'exige pour scanner le Bluetooth).");
            startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
            return;
        }
        if (scanning) return;
        scanner = ad.getBluetoothLeScanner();
        List<ScanFilter> f = Collections.singletonList(
                new ScanFilter.Builder().setManufacturerData(APPLE, new byte[0]).build());
        ScanSettings s = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setReportDelay(0).build();
        scanner.startScan(f, s, cb);
        scanning = true;
        status.setText("Écoute en cours…");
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
                    seen(r, md, j + 2, al);
                    return;
                }
                j += 2 + al;
            }
        }

        @Override
        public void onScanFailed(int code) {
            ui.post(() -> status.setText("Échec du scan (code " + code + "). Relancez l'appli."));
            scanning = false;
        }
    };

    void seen(ScanResult r, byte[] md, int o, int len) {
        String mac = r.getDevice().getAddress();
        int rssi = r.getRssi();
        ui.post(() -> {
            Dev d = devs.get(mac);
            if (d == null) { d = new Dev(); d.mac = mac; devs.put(mac, d); }
            d.away = len == 0x11;
            if (d.away) {
                d.kind = "Écouteurs Apple (loin de leur iPhone)";
            } else if (len >= 7) {
                int model = (md[o + 1] & 0xFF) << 8 | (md[o + 2] & 0xFF);
                d.kind = model(model);
                int l = md[o + 4] >> 4 & 0xF, rr = md[o + 4] & 0xF, c = md[o + 5] & 0xF;
                d.extra = "écouteurs " + batt(l) + " / " + batt(rr) + " · boîtier " + batt(c);
            } else {
                d.kind = "Écouteurs Apple";
            }
            d.raw = rssi;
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
            default: return String.format("Écouteurs Apple (modèle %04x)", m);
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

    final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            Dev t = target();
            if (t == null) {
                big.setText("—");
                big.setTextColor(Color.GRAY);
                hint.setText(scanning ? "Rien capté. Bougez dans la maison." : "");
                bar.setProgress(0);
            } else {
                int v = (int) Math.round(t.ema);
                big.setText(v + " dBm");
                int p = Math.max(0, Math.min(60, v + 100));
                bar.setProgress(p);
                int col = v >= -50 ? Color.rgb(255, 70, 60) : v >= -65 ? Color.rgb(255, 160, 40)
                        : v >= -78 ? Color.rgb(240, 220, 60) : Color.rgb(90, 160, 255);
                big.setTextColor(col);
                hint.setText(v >= -50 ? "Brûlant : moins d'un mètre !" : v >= -65 ? "Chaud : quelques mètres"
                        : v >= -78 ? "Tiède : même zone de la maison" : "Froid : loin");
            }
            list.removeAllViews();
            List<Dev> all = new ArrayList<>(devs.values());
            all.sort((a, c) -> Double.compare(c.ema, a.ema));
            for (Dev d : all) {
                boolean on = t == d;
                TextView tv = text((on ? "▶ " : "") + d.kind + "\n" + d.mac + " · " + Math.round(d.ema) + " dBm"
                        + (d.extra.isEmpty() ? "" : " · " + d.extra), 15, on ? Color.WHITE : Color.LTGRAY);
                tv.setPadding(0, dp(8), 0, dp(8));
                tv.setOnClickListener(v -> locked = d.mac);
                list.addView(tv);
            }
            if (locked != null && !devs.containsKey(locked)) {
                status.setText("L'adresse suivie a disparu (elle change toutes les ~15 min) : retour au plus fort.");
                locked = null;
            } else if (scanning) {
                status.setText(locked != null ? "Suivi : " + locked : "Suivi : le signal le plus fort");
            }
            ui.postDelayed(this, 300);
        }
    };

    // Bip de plus en plus rapide quand on se rapproche
    final Runnable beeper = new Runnable() {
        @Override
        public void run() {
            Dev t = target();
            long delay = 1000;
            if (t != null) {
                double v = Math.max(-100, Math.min(-40, t.ema));
                delay = (long) (80 + (1 - (v + 100) / 60.0) * 1400);  // -40 dBm : 80 ms, -100 dBm : 1,5 s
                if (sound) tone.startTone(ToneGenerator.TONE_PROP_BEEP, 60);
            }
            ui.postDelayed(this, delay);
        }
    };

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
