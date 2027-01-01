package com.isdd.dancetv;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

/** Hosts the existing game view on a system-provided external display. */
final class PadGamePresentation extends Presentation {
    private FrameLayout stage;
    private View boundaryTest;

    PadGamePresentation(Context context, Display display) {
        super(context, display);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        stage = new FrameLayout(getContext());
        stage.setLayoutParams(new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        FrameLayout viewport = new FrameLayout(getContext()) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int width = MeasureSpec.getSize(widthSpec);
                int height = MeasureSpec.getSize(heightSpec);
                FrameLayout.LayoutParams size = (FrameLayout.LayoutParams) stage.getLayoutParams();
                size.width = Math.min(width, height * 16 / 9);
                size.height = Math.min(height, width * 9 / 16);
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        viewport.setBackgroundColor(Color.BLACK);
        viewport.addView(stage);
        boundaryTest = new View(getContext()) {
            private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas canvas) {
                float width = Math.max(3f, getHeight() / 280f);
                float inset = width / 2;
                line.setColor(Color.YELLOW);
                line.setStyle(Paint.Style.STROKE);
                line.setStrokeWidth(width);
                canvas.drawRect(stage.getLeft() + inset, stage.getTop() + inset,
                        stage.getRight() - inset, stage.getBottom() - inset, line);
            }
        };
        boundaryTest.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        boundaryTest.setVisibility(View.GONE);
        viewport.addView(boundaryTest, new FrameLayout.LayoutParams(-1, -1));
        setContentView(viewport);
    }

    static Display.Mode outputMode(Display display, int height) {
        Display.Mode current = display.getMode();
        Display.Mode best = null;
        float nearestRefresh = Float.POSITIVE_INFINITY;
        for (Display.Mode mode : display.getSupportedModes()) {
            if (mode.getPhysicalHeight() != height || mode.getPhysicalWidth() != height * 16 / 9)
                continue;
            if (mode.getModeId() == current.getModeId()) return mode;
            float difference = Math.abs(mode.getRefreshRate() - current.getRefreshRate());
            if (difference < nearestRefresh) {
                nearestRefresh = difference;
                best = mode;
            }
        }
        return best;
    }

    boolean requestOutputHeight(int height) {
        Display.Mode mode = height == 0 ? null : outputMode(getDisplay(), height);
        if (height != 0 && mode == null) return false;
        WindowManager.LayoutParams attrs = getWindow().getAttributes();
        attrs.preferredDisplayModeId = mode == null ? 0 : mode.getModeId();
        getWindow().setAttributes(attrs);
        return true;
    }

    boolean isBoundaryTestVisible() {
        return boundaryTest.getVisibility() == View.VISIBLE;
    }

    void setBoundaryTestVisible(boolean visible) {
        boundaryTest.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    FrameLayout stage() {
        return stage;
    }

    void showGame(View view) {
        if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
        stage.removeAllViews();
        stage.addView(view, new FrameLayout.LayoutParams(-1, -1));
    }
}
