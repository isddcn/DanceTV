package com.isdd.dancetv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/** Camera edge warning. Repaints only when its text, side or color changes. */
final class CameraBoundaryView extends View {
    static final long LOST_WARNING_MS = 450L;
    static final long LOST_PAUSE_MS = 2200L;
    private static final long COLOR_INTERVAL_MS = 700L;
    private static final float ENTER_MARGIN = .14f;
    private static final float LEAVE_MARGIN = .20f;
    private static final int[] TORSO_POINTS = {11, 12, 23, 24};

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tile = new Path();
    private final RectF tileBounds = new RectF();
    private final float[] corners = new float[8];
    private final float density;
    private final Runnable changeColor = new Runnable() {
        @Override public void run() {
            red = !red;
            invalidate();
            postDelayed(this, COLOR_INTERVAL_MS);
        }
    };
    private boolean red;
    private int side = 1;
    private String message = "";
    private String[] glyphs = new String[0];

    CameraBoundaryView(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextAlign(Paint.Align.CENTER);
        setFocusable(false);
        setClickable(false);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    static int warningSide(float[][] pose, int previous) {
        if (pose == null || pose.length <= 24) return 0;
        float left = 1f, right = 0f;
        int visible = 0;
        for (int i : TORSO_POINTS) {
            float[] point = pose[i];
            if (point == null || point.length < 3 || point[2] < .5f
                    || Float.isNaN(point[1]) || Float.isInfinite(point[1])) continue;
            left = Math.min(left, point[1]);
            right = Math.max(right, point[1]);
            visible++;
        }
        if (visible < 2) return 0;
        float leftMargin = previous < 0 ? LEAVE_MARGIN : ENTER_MARGIN;
        float rightMargin = previous > 0 ? LEAVE_MARGIN : ENTER_MARGIN;
        boolean nearLeft = left < leftMargin;
        boolean nearRight = right > 1f - rightMargin;
        if (nearLeft && nearRight) return left < 1f - right ? -1 : 1;
        if (nearLeft) return -1;
        return nearRight ? 1 : 0;
    }

    void update(int direction, String value) {
        if (side == direction && message.equals(value)) return;
        side = direction;
        if (!message.equals(value)) {
            message = value;
            glyphs = new String[value.codePointCount(0, value.length())];
            int offset = 0;
            for (int i = 0; i < glyphs.length; i++) {
                int next = offset + Character.charCount(value.codePointAt(offset));
                glyphs[i] = value.substring(offset, next);
                offset = next;
            }
        }
        invalidate();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        red = false;
        postDelayed(changeColor, COLOR_INTERVAL_MS);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(changeColor);
        super.onDetachedFromWindow();
    }

    private final int[] screenOrigin = new int[2];

    boolean coversScreenPoint(int screenX,int screenY) {
        if(!isShown() || getWidth()==0 || getHeight()==0)return false;
        getLocationOnScreen(screenOrigin);
        float x=screenX-screenOrigin[0],y=screenY-screenOrigin[1];
        float border=4f*density;
        return tileBounds.contains(x,y) || x<border || x>=getWidth()-border
                || y<border || y>=getHeight()-border;
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        float border = 4f * density;
        paint.setColor(red ? CameraHandCursorView.LEFT_HAND_COLOR : CameraHandCursorView.RIGHT_HAND_COLOR);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(border);
        canvas.drawRect(border / 2f, border / 2f, w - border / 2f, h - border / 2f, paint);
        if (glyphs.length == 0) return;

        float textSize = Math.min(22f * density, h * .55f / glyphs.length);
        float step = 1.18f * textSize, pad = 10f * density;
        float tileWidth = textSize + pad * 2f, tileHeight = step * glyphs.length + pad * 2f;
        float x = side < 0 ? 0f : w - tileWidth;
        float top = (h - tileHeight) / 2f;
        float radius = 13f * density;
        corners[0] = corners[1] = corners[6] = corners[7] = side < 0 ? 0f : radius;
        corners[2] = corners[3] = corners[4] = corners[5] = side < 0 ? radius : 0f;
        tileBounds.set(x, top, x + tileWidth, top + tileHeight);
        tile.reset();
        tile.addRoundRect(tileBounds, corners, Path.Direction.CW);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawPath(tile, paint);
        paint.setTextSize(textSize);
        paint.setColor(Color.WHITE);
        float baseline = top + pad + (step - paint.ascent() - paint.descent()) / 2f;
        for (String glyph : glyphs) {
            canvas.drawText(glyph, x + tileWidth / 2f, baseline, paint);
            baseline += step;
        }
    }
}
