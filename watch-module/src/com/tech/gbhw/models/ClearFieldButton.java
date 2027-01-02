package com.tech.gbhw.models;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.inputmethodservice.InputMethodService;
import android.util.AttributeSet;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;
import java.lang.ref.WeakReference;

public final class ClearFieldButton extends View {
    private static final String TAG = "GBHW_WatchClear";
    private static volatile WeakReference<InputMethodService> imeRef = new WeakReference<>(null);

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint xPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public static void registerIme(InputMethodService ime) {
        imeRef = new WeakReference<>(ime);
    }

    public ClearFieldButton(Context context) {
        super(context);
        init(context);
    }

    public ClearFieldButton(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public ClearFieldButton(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context ctx) {
        float d = ctx.getResources().getDisplayMetrics().density;
        bgPaint.setStyle(Paint.Style.FILL);
        bgPaint.setColor(0xFF2C2C2E);

        xPaint.setStyle(Paint.Style.STROKE);
        xPaint.setStrokeWidth(Math.max(2f, 2.2f * d));
        xPaint.setStrokeCap(Paint.Cap.ROUND);
        xPaint.setColor(0xFFFFFFFF);

        setClickable(true);
        setContentDescription("Очистить поле");
        setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                clearAll(v);
            }
        });
    }

    private static void clearAll(View clicked) {
        try {
            // 1. Clear host app's InputConnection text
            InputMethodService ime = imeRef.get();
            if (ime != null) {
                InputConnection ic = ime.getCurrentInputConnection();
                if (ic != null) {
                    ic.finishComposingText();
                    CharSequence before = ic.getTextBeforeCursor(10000, 0);
                    CharSequence after = ic.getTextAfterCursor(10000, 0);
                    int bLen = before != null ? before.length() : 0;
                    int aLen = after != null ? after.length() : 0;
                    if (bLen > 0 || aLen > 0) {
                        ic.deleteSurroundingText(bLen, aLen);
                    }
                    Log.i(TAG, "Cleared InputConnection text (" + bLen + "+" + aLen + " chars)");
                }
            }
            // 2. Also clear WearVoiceEditText in the voice panel
            View root = clicked.getRootView();
            if (root instanceof ViewGroup) {
                clearEditTexts((ViewGroup) root);
            }
        } catch (Throwable t) {
            Log.w(TAG, "clearAll error: " + t.getMessage());
        }
    }

    private static void clearEditTexts(ViewGroup vg) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View child = vg.getChildAt(i);
            if (child instanceof EditText) {
                ((EditText) child).setText("");
            } else if (child instanceof ViewGroup) {
                clearEditTexts((ViewGroup) child);
            }
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float r = Math.min(cx, cy) - 2f;
        canvas.drawCircle(cx, cy, r, bgPaint);

        float arm = r * 0.36f;
        canvas.drawLine(cx - arm, cy - arm, cx + arm, cy + arm, xPaint);
        canvas.drawLine(cx + arm, cy - arm, cx - arm, cy + arm, xPaint);
    }
}
