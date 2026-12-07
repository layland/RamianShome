package com.layland.ramianshome;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

final class ControlIcon extends Drawable {
    static final int HOME = 0, MODE = 1, ENERGY = 2, BILL = 3, REFRESH = 4, MORE = 5, LIGHT = 6, CLOCK = 7;
    private final int icon;
    private final int size;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    ControlIcon(int icon, int color, int size) {
        this.icon = icon;
        this.size = size;
        paint.setColor(color);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(1.8f);
        setBounds(0, 0, size, size);
    }

    @Override public int getIntrinsicWidth() { return size; }
    @Override public int getIntrinsicHeight() { return size; }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        canvas.save();
        canvas.translate(bounds.left, bounds.top);
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f);
        paint.setStyle(Paint.Style.STROKE);
        switch (icon) {
            case HOME:
                line(canvas, 3, 11, 12, 4, 21, 11);
                line(canvas, 5, 10, 5, 20, 10, 20, 10, 15, 14, 15, 14, 20, 19, 20, 19, 10);
                break;
            case MODE:
                canvas.drawRoundRect(5, 3, 19, 21, 2, 2, paint);
                canvas.drawCircle(14, 12, 1, paint);
                break;
            case ENERGY:
                line(canvas, 13, 3, 5, 13, 11, 13, 10, 21, 19, 10, 13, 10, 13, 3);
                break;
            case BILL:
                line(canvas, 6, 4, 18, 4, 18, 21, 15, 19, 12, 21, 9, 19, 6, 21, 6, 4);
                line(canvas, 9, 9, 15, 9);
                line(canvas, 9, 13, 15, 13);
                break;
            case REFRESH:
                canvas.drawArc(4, 4, 20, 20, 45, 290, false, paint);
                line(canvas, 20, 4, 20, 8, 16, 8);
                break;
            case LIGHT:
                canvas.drawArc(6, 3, 18, 15, 130, 280, false, paint);
                line(canvas, 7, 13, 9, 16, 9, 18, 15, 18, 15, 16, 17, 13);
                line(canvas, 10, 21, 14, 21);
                break;
            case CLOCK:
                canvas.drawCircle(12, 12, 8.5f, paint);
                line(canvas, 12, 7, 12, 12, 15.5f, 14);
                break;
            case MORE:
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(5, 12, 1.6f, paint);
                canvas.drawCircle(12, 12, 1.6f, paint);
                canvas.drawCircle(19, 12, 1.6f, paint);
                break;
            default:
                break;
        }
        canvas.restore();
    }

    private void line(Canvas canvas, float... points) {
        Path path = new Path();
        path.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
        canvas.drawPath(path, paint);
    }

    @Override public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override public void setColorFilter(ColorFilter filter) {
        paint.setColorFilter(filter);
        invalidateSelf();
    }

    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
