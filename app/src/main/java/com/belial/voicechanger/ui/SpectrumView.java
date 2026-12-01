package com.belial.voicechanger.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

import com.belial.voicechanger.nativebridge.NativeVoiceEngine;

/**
 * Hardware-accelerated 60fps Studio Pro Real-Time Audio Visualizer:
 *  - 32-band logarithmic FFT spectrum analyzer with peak hold caps
 *  - Dual Input/Output VU dBFS meter bars
 *  - Dynamic Duixian 2.0 Shout Trigger energy gauge
 *  - Live F0 Pitch (Hz), Latency (ms), VAD indicator, and Active Core badge
 */
public class SpectrumView extends View {

    private final float[] smoothBins = new float[32];
    private final float[] peakCaps = new float[32];

    private float inRmsDb = -90f;
    private float outRmsDb = -90f;
    private float outPeakDb = -90f;
    private float pitchHz = 0f;
    private float latencyMs = 0f;
    private float shoutLevel = 0f;
    private float duckGain = 1f;
    private boolean vadActive = false;
    private int activeCore = 0;
    private boolean aiLoaded = false;
    private boolean daemonMode = false;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint capPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint meterBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint meterPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private Shader barShader;
    private int lastH = 0;

    public SpectrumView(Context context) {
        super(context);
        bgPaint.setColor(0xFF0E1422);
        gridPaint.setColor(0x2238BDF8);
        gridPaint.setStrokeWidth(1.5f);
        capPaint.setColor(0xFFFF2E63);
        textPaint.setColor(0xFFCBD5E1);
        textPaint.setTextSize(28f);
        meterBgPaint.setColor(0xFF1E293B);
    }

    public void updateTelemetry(float[] t, boolean fromDaemon) {
        if (t == null || t.length < NativeVoiceEngine.TELEMETRY_SIZE) return;
        inRmsDb = t[0];
        outRmsDb = t[2];
        outPeakDb = t[3];
        pitchHz = t[4];
        latencyMs = t[5];
        shoutLevel = t[6];
        duckGain = t[7];
        vadActive = t[8] > 0.5f;
        activeCore = Math.round(t[9]);
        aiLoaded = t[10] > 0.5f;
        daemonMode = fromDaemon;

        for (int i = 0; i < 32; i++) {
            float v = Math.max(0f, Math.min(1f, t[12 + i]));
            smoothBins[i] = smoothBins[i] * 0.45f + v * 0.55f;
            if (smoothBins[i] >= peakCaps[i]) {
                peakCaps[i] = smoothBins[i];
            } else {
                peakCaps[i] = Math.max(0f, peakCaps[i] - 0.018f);
            }
        }
        postInvalidateOnAnimation();
    }

    public void decayIdle() {
        for (int i = 0; i < 32; i++) {
            smoothBins[i] *= 0.85f;
            peakCaps[i] = Math.max(0f, peakCaps[i] - 0.02f);
        }
        inRmsDb = Math.max(-90f, inRmsDb - 3f);
        outRmsDb = Math.max(-90f, outRmsDb - 3f);
        shoutLevel *= 0.85f;
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float pad = 18f;
        rect.set(0, 0, w, h);
        canvas.drawRoundRect(rect, 24f, 24f, bgPaint);

        // Top telemetry header strip
        float headerH = 44f;
        textPaint.setTextSize(Math.max(22f, Math.min(28f, w * 0.026f)));
        String coreTag = activeCore == 1 ? "ONNX AI" : (activeCore == 2 ? "AI+DSP 混合" : "C++ 声码器");
        String srcTag = daemonMode ? "ROOT DAEMON" : "LOCAL";
        String pitchStr = pitchHz > 45f ? String.format("F0 %.0fHz", pitchHz) : "F0 --";
        String info = String.format("%s · %s · %s · %.1fms", coreTag, srcTag, pitchStr, latencyMs);

        textPaint.setColor(0xFF94A3B8);
        canvas.drawText(info, pad, pad + 24f, textPaint);

        // VAD green dot on top right
        meterPaint.setColor(vadActive ? 0xFF00E676 : 0xFF475569);
        canvas.drawCircle(w - pad - 14f, pad + 15f, 10f, meterPaint);
        textPaint.setColor(vadActive ? 0xFF00E676 : 0xFF64748B);
        String vadTxt = vadActive ? "人声" : "静默";
        float vw = textPaint.measureText(vadTxt);
        canvas.drawText(vadTxt, w - pad - 32f - vw, pad + 24f, textPaint);

        // Spectrum chart area
        float specTop = pad + headerH + 6f;
        float meterAreaH = 66f;
        float specBottom = h - pad - meterAreaH;
        float specH = Math.max(40f, specBottom - specTop);

        if (lastH != h || barShader == null) {
            lastH = h;
            barShader = new LinearGradient(0, specBottom, 0, specTop,
                new int[]{0xFF00E5FF, 0xFF7C4DFF, 0xFFFF2E63},
                new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP);
        }
        barPaint.setShader(barShader);

        // Subtle horizontal dB grid lines
        for (int g = 0; g <= 3; g++) {
            float gy = specTop + specH * (g / 3f);
            canvas.drawLine(pad, gy, w - pad, gy, gridPaint);
        }

        // 32 FFT bars
        float innerW = w - pad * 2f;
        float slotW = innerW / 32f;
        float barW = Math.max(4f, slotW * 0.68f);
        for (int i = 0; i < 32; i++) {
            float bx = pad + i * slotW + (slotW - barW) * 0.5f;
            float bh = Math.max(3f, smoothBins[i] * specH);
            rect.set(bx, specBottom - bh, bx + barW, specBottom);
            canvas.drawRoundRect(rect, 4f, 4f, barPaint);

            float capY = specBottom - Math.max(4f, peakCaps[i] * specH);
            rect.set(bx, capY - 4f, bx + barW, capY);
            canvas.drawRoundRect(rect, 2f, 2f, capPaint);
        }

        // Bottom Dual VU Meters (IN / OUT) + Shout Meter
        float mTop = specBottom + 14f;
        float barH = 14f;
        float labelW = 68f;
        float meterW = Math.max(60f, (innerW - labelW * 2f - 24f) * 0.5f);

        drawMeter(canvas, "IN", pad, mTop, labelW, meterW, barH, dbToNorm(inRmsDb), 0xFF38BDF8);
        drawMeter(canvas, "OUT", pad + labelW + meterW + 24f, mTop, labelW, meterW, barH,
            dbToNorm(outRmsDb), outPeakDb > -1.5f ? 0xFFFF2E63 : 0xFF00E676);

        // Second row: Dynamic Shout meter & BGM Duck indicator
        float row2Y = mTop + 28f;
        drawMeter(canvas, "怒吼", pad, row2Y, labelW, meterW, barH, shoutLevel, 0xFFFF9100);
        float duckPct = Math.max(0f, Math.min(1f, 1f - duckGain));
        drawMeter(canvas, "闪避", pad + labelW + meterW + 24f, row2Y, labelW, meterW, barH, duckPct, 0xFFE040FB);
    }

    private void drawMeter(Canvas c, String label, float x, float y, float labelW,
                           float barW, float barH, float norm, int color) {
        textPaint.setColor(0xFF94A3B8);
        c.drawText(label, x, y + barH, textPaint);
        float bx = x + labelW;
        rect.set(bx, y + 2f, bx + barW, y + 2f + barH);
        c.drawRoundRect(rect, 7f, 7f, meterBgPaint);
        float fill = Math.max(0f, Math.min(1f, norm)) * barW;
        if (fill > 2f) {
            meterPaint.setColor(color);
            rect.set(bx, y + 2f, bx + fill, y + 2f + barH);
            c.drawRoundRect(rect, 7f, 7f, meterPaint);
        }
    }

    private static float dbToNorm(float db) {
        return Math.max(0f, Math.min(1f, (db + 64f) / 64f));
    }
}
