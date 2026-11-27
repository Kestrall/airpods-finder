package fr.maison.airpods;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

/** Radar animé : faisceau qui tourne, ondes qui pulsent plus vite et changent de couleur quand on approche. */
public class RadarView extends View {
    final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), sweep = new Paint(Paint.ANTI_ALIAS_FLAG),
            wave = new Paint(Paint.ANTI_ALIAS_FLAG), arc = new Paint(Paint.ANTI_ALIAS_FLAG),
            big = new Paint(Paint.ANTI_ALIAS_FLAG), small = new Paint(Paint.ANTI_ALIAS_FLAG),
            core = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Matrix m = new Matrix();
    final RectF r = new RectF();
    double value = Double.NaN, shown = Double.NaN;
    boolean listening;
    float phase;
    long last = SystemClock.uptimeMillis();

    public RadarView(Context c) {
        super(c);
        float d = getResources().getDisplayMetrics().density;
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(1.5f * d);
        ring.setColor(0x26FFFFFF);
        wave.setStyle(Paint.Style.STROKE);
        wave.setStrokeWidth(3 * d);
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeWidth(10 * d);
        arc.setStrokeCap(Paint.Cap.ROUND);
        big.setColor(Color.WHITE);
        big.setTextAlign(Paint.Align.CENTER);
        big.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        small.setTextAlign(Paint.Align.CENTER);
        small.setTypeface(Typeface.DEFAULT_BOLD);
    }

    void set(double v, boolean listening) {
        value = v;
        this.listening = listening;
    }

    @Override
    protected void onDraw(Canvas c) {
        long now = SystemClock.uptimeMillis();
        float dt = Math.min(0.1f, (now - last) / 1000f);
        last = now;
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float R = Math.min(cx, cy) * 0.86f;
        boolean has = !Double.isNaN(value);
        if (has) shown = Double.isNaN(shown) ? value : shown + (value - shown) * Math.min(1, dt * 6);
        double p = has ? Math.max(0, Math.min(1, (shown + 100) / 60.0)) : 0;  // -100 → 0, -40 → 1
        int col = has ? MainActivity.heat(shown) : 0xFF4DA3FF;

        for (int i = 1; i <= 4; i++) c.drawCircle(cx, cy, R * i / 4f, ring);
        c.drawLine(cx - R, cy, cx + R, cy, ring);
        c.drawLine(cx, cy - R, cx, cy + R, ring);

        // Faisceau tournant
        if (listening) {
            float angle = (now % 3000) / 3000f * 360f;
            SweepGradient g = new SweepGradient(cx, cy, new int[]{0x00FFFFFF, 0x00FFFFFF, (col & 0x00FFFFFF) | 0x66000000},
                    new float[]{0f, 0.75f, 1f});
            m.setRotate(angle, cx, cy);
            g.setLocalMatrix(m);
            sweep.setShader(g);
            c.drawCircle(cx, cy, R, sweep);
        }

        // Ondes : plus on est près, plus elles sont rapides
        if (has) {
            phase += dt * (0.35f + 1.9f * (float) p);
            for (int i = 0; i < 3; i++) {
                float f = (phase + i / 3f) % 1f;
                wave.setColor(col);
                wave.setAlpha((int) (200 * (1 - f)));
                c.drawCircle(cx, cy, R * (0.18f + 0.82f * f), wave);
            }
        }

        // Jauge de proximité
        r.set(cx - R - arc.getStrokeWidth(), cy - R - arc.getStrokeWidth(), cx + R + arc.getStrokeWidth(), cy + R + arc.getStrokeWidth());
        arc.setColor(0x1AFFFFFF);
        c.drawArc(r, 135, 270, false, arc);
        if (has) {
            arc.setColor(col);
            c.drawArc(r, 135, (float) (270 * p), false, arc);
        }

        // Cœur et texte
        core.setColor(0xCC120C2C);
        c.drawCircle(cx, cy, R * 0.42f, core);
        big.setTextSize(R * 0.30f);
        small.setTextSize(R * 0.11f);
        if (has) {
            big.setColor(Color.WHITE);
            c.drawText(String.valueOf(Math.round(shown)), cx, cy + R * 0.06f, big);
            small.setColor(col);
            c.drawText(MainActivity.word(shown).toUpperCase(), cx, cy + R * 0.24f, small);
        } else {
            big.setColor(0x66FFFFFF);
            c.drawText("…", cx, cy + R * 0.06f, big);
            small.setColor(0x99FFFFFF);
            c.drawText(listening ? "RECHERCHE" : "EN PAUSE", cx, cy + R * 0.24f, small);
        }
        postInvalidateOnAnimation();
    }
}
