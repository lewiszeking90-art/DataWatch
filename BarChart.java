package com.datawatch.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** Histogramme empilé sur 24 heures (mobile + Wi-Fi). Toucher une barre pour la sélectionner. */
public class BarChart extends View {

    interface OnSelect {
        void onSelect(int index);
    }

    private static final int N = 24;
    private static final int MOB = 0xFFFFA14A;
    private static final int WIFI = 0xFF5CC8FF;
    private static final int TRACK = 0xFF1B2330;

    private long[] mob = new long[N];
    private long[] wifi = new long[N];
    private String[] labels = new String[N];
    private int sel = N - 1;
    private OnSelect cb;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();

    public BarChart(Context c) {
        super(c);
        t.setColor(0xFF8795A8);
        t.setTextSize(dp(10));
        t.setTextAlign(Paint.Align.CENTER);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    void setData(long[] m, long[] w, String[] l) {
        mob = m;
        wifi = w;
        labels = l;
        invalidate();
    }

    void setSelected(int i) {
        sel = i;
        invalidate();
    }

    void setOnSelect(OnSelect c) {
        cb = c;
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth();
        float h = getHeight();
        float labelH = dp(20);
        float chartH = h - labelH;
        long max = 1;
        for (int i = 0; i < N; i++) max = Math.max(max, mob[i] + wifi[i]);

        float slot = w / N;
        float bw = slot * 0.62f;
        float rad = dp(3);

        for (int i = 0; i < N; i++) {
            float cx = slot * i + slot / 2f;
            float left = cx - bw / 2f;
            float right = cx + bw / 2f;

            p.setColor(TRACK);
            p.setAlpha(255);
            r.set(left, 0, right, chartH);
            c.drawRoundRect(r, rad, rad, p);

            long total = mob[i] + wifi[i];
            if (total > 0) {
                float bh = (float) total / max * (chartH - dp(2));
                if (bh < dp(3)) bh = dp(3);
                float wifiH = bh * wifi[i] / total;
                int alpha = i == sel ? 255 : 130;

                p.setColor(MOB);
                p.setAlpha(alpha);
                r.set(left, chartH - bh, right, chartH);
                c.drawRoundRect(r, rad, rad, p);

                if (wifiH > 0) {
                    p.setColor(WIFI);
                    p.setAlpha(alpha);
                    r.set(left, chartH - wifiH, right, chartH);
                    c.drawRoundRect(r, rad, rad, p);
                }
            }

            if (i == sel) {
                t.setColor(0xFFEAF0F7);
            } else {
                t.setColor(0xFF8795A8);
            }
            if (i % 4 == 0 || i == sel) {
                String lab = labels[i] == null ? "" : labels[i];
                c.drawText(lab, cx, h - dp(4), t);
            }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int a = e.getAction();
        if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE
                || a == MotionEvent.ACTION_UP) {
            int i = (int) (e.getX() / (getWidth() / (float) N));
            if (i < 0) i = 0;
            if (i > N - 1) i = N - 1;
            if (i != sel) {
                sel = i;
                invalidate();
                if (cb != null) cb.onSelect(i);
            }
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            if (a == MotionEvent.ACTION_UP) performClick();
            return true;
        }
        return super.onTouchEvent(e);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
