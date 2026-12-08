package com.layland.ramianshome;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

final class ControlIcon extends Drawable {
    static final int HOME = 0, BILL = 1, REFRESH = 2, MORE = 3, CLOCK = 4;
    static final int POWER = 5, HELP = 6, CHECK = 7, MINUS = 8, PLUS = 9;
    static final int BULB = 10, STATE_ON = 11, STATE_OFF = 12, CHEVRON_DOWN = 13;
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
            case BILL:
                line(canvas, 6, 4, 18, 4, 18, 21, 15, 19, 12, 21, 9, 19, 6, 21, 6, 4);
                line(canvas, 9, 9, 15, 9);
                line(canvas, 9, 13, 15, 13);
                break;
            case REFRESH:
                canvas.drawArc(4, 4, 20, 20, 45, 290, false, paint);
                line(canvas, 20, 4, 20, 8, 16, 8);
                break;
            case CLOCK:
                canvas.drawCircle(12, 12, 8.5f, paint);
                line(canvas, 12, 7, 12, 12, 15.5f, 14);
                break;
            case POWER:
                canvas.drawArc(4.5f, 4.5f, 19.5f, 19.5f, -50, 280, false, paint);
                line(canvas, 12, 3, 12, 11);
                break;
            case HELP:
                canvas.drawCircle(12, 12, 8.5f, paint);
                line(canvas, 9, 9, 10.5f, 7.5f, 13.8f, 7.5f, 15, 9, 15, 10.5f, 12, 13);
                canvas.drawPoint(12, 16.5f, paint);
                break;
            case CHECK:
                line(canvas, 5, 12, 10, 17, 19, 7);
                break;
            case MINUS:
                line(canvas, 7, 12, 17, 12);
                break;
            case PLUS:
                line(canvas, 7, 12, 17, 12);
                line(canvas, 12, 7, 12, 17);
                break;
            case CHEVRON_DOWN:
                line(canvas, 5, 9, 12, 16, 19, 9);
                break;
            case BULB:
                canvas.drawArc(6, 3, 18, 15, 130, 280, false, paint);
                line(canvas, 7, 13, 9, 16, 9, 18, 15, 18, 15, 16, 17, 13);
                line(canvas, 10, 21, 14, 21);
                break;
            case STATE_ON:
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(12, 12, 8, paint);
                break;
            case STATE_OFF:
                paint.setStrokeWidth(3.2f);
                canvas.drawCircle(12, 12, 8, paint);
                paint.setStrokeWidth(1.8f);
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
