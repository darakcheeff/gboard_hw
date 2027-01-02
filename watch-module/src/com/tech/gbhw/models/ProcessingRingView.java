package com.tech.gbhw.models;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.View;
import java.lang.ref.WeakReference;

public final class ProcessingRingView extends View {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile WeakReference<ProcessingRingView> activeView = new WeakReference<>(null);
    private static volatile boolean spinningState = false;

    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private float angle = 0f;
    private boolean spinning = false;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!spinning) return;
            angle = (angle + 12f) % 360f;
            invalidate();
            postDelayed(this, 16);
        }
    };

    public ProcessingRingView(Context context) {
        super(context);
        init(context);
    }

    public ProcessingRingView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public ProcessingRingView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context ctx) {
        float density = ctx.getResources().getDisplayMetrics().density;
        float stroke = Math.max(3f, 3.5f * density);

        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeWidth(stroke);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);
        arcPaint.setColor(0xFF4DA3FF); // bright blue-cyan spinner arc

        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeWidth(stroke);
        trackPaint.setColor(0x334DA3FF); // subtle translucent ring track

        setClickable(false);
        setFocusable(false);
        setVisibility(GONE);
    }

    public static void setSpinning(final boolean active) {
        spinningState = active;
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                ProcessingRingView v = activeView.get();
                if (v != null) {
                    v.applySpinning(active);
                }
            }
        });
    }

    private void applySpinning(boolean active) {
        if (this.spinning == active) return;
        this.spinning = active;
        removeCallbacks(ticker);
        if (active) {
            setVisibility(VISIBLE);
            post(ticker);
        } else {
            setVisibility(GONE);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        activeView = new WeakReference<>(this);
        applySpinning(spinningState);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(ticker);
        spinning = false;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!spinning) return;
        float pad = arcPaint.getStrokeWidth() / 2f + 2f;
        oval.set(pad, pad, getWidth() - pad, getHeight() - pad);
        canvas.drawOval(oval, trackPaint);
        canvas.drawArc(oval, angle, 105f, false, arcPaint);
    }
}
