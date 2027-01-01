package com.zaka.aura;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;

public class Ui {
    public static final int BLUE = 0xFF0A84FF;
    public static final int BG = 0xFFF2F2F7;
    public static final int INK = 0xFF1C1C1E;
    public static final int SUB = 0xFF8E8E93;
    public static final int CARD = 0xFFFFFFFF;
    public static final int GREEN = 0xFF34C759;
    public static final int ORANGE = 0xFFFF9500;
    public static final int PURPLE = 0xFFAF52DE;
    public static final int RED = 0xFFFF3B30;
    public static final int TEAL = 0xFF30B0C7;
    public static final int FILL = 0xFFE9E9EF;

    public static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    public static GradientDrawable round(Context c, int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable stroke(Context c, int fill, int strokeColor, float radiusDp, float strokeDp) {
        GradientDrawable g = round(c, fill, radiusDp);
        g.setStroke(dp(c, strokeDp), strokeColor);
        return g;
    }

    public static void shadow(View v, Context c) {
        v.setElevation(dp(c, 1.5f));
    }

    public static int alpha(int color, float a) {
        return Color.argb((int) (a * 255), Color.red(color), Color.green(color), Color.blue(color));
    }
}
