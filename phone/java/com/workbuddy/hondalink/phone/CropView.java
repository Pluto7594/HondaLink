package com.workbuddy.hondalink.phone;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * 自定义裁剪视图:
 *  - 视图中央按目标宽高比(核心展示区比例)画出裁剪框, 框外区域半透明遮罩;
 *  - 单指拖动、双指捏合缩放, 图片始终覆盖裁剪框(不会露出底色);
 *  - {@link #getCroppedBitmap()} 按裁剪框映射回原图像素并输出。
 */
public class CropView extends View {
    private Bitmap bmp;
    private final Matrix matrix = new Matrix();
    private final float[] mv = new float[9];
    private final RectF crop = new RectF();
    private float aspect = 1.8f;
    private float minScale = 1f;
    private float maxScale = 6f;
    private float baseScale = 1f;
    private float density = 1f;

    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint dimPaint = new Paint();
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private ScaleGestureDetector sgd;
    private int activePointerId = -1;
    private float lastX, lastY;

    public CropView(Context c) {
        super(c);
        init();
    }

    public CropView(Context c, AttributeSet a) {
        super(c, a);
        init();
    }

    private void init() {
        density = getResources().getDisplayMetrics().density;
        dimPaint.setColor(0xB00B0F16);
        dimPaint.setStyle(Paint.Style.FILL);
        borderPaint.setColor(0xFFF6C87A);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(Math.max(2f, 2f * density));
        gridPaint.setColor(0x66FFFFFF);
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(Math.max(1f, 1f * density));
        sgd = new ScaleGestureDetector(getContext(), new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector det) {
                if (bmp == null) return true;
                float s = currentScale();
                float ns = clamp(s * det.getScaleFactor(), minScale, maxScale);
                float f = ns / s;
                matrix.postScale(f, f, det.getFocusX(), det.getFocusY());
                clampTranslate();
                invalidate();
                return true;
            }
        });
        setClickable(true);
    }

    public void setAspect(float a) {
        if (a > 0.05f && a < 20f) aspect = a;
        requestLayout();
        invalidate();
    }

    public void setBitmap(Bitmap b) {
        bmp = b;
        if (getWidth() > 0 && getHeight() > 0) {
            computeCrop(getWidth(), getHeight());
            fit();
        }
        invalidate();
    }

    public void reset() {
        if (bmp != null) {
            fit();
            invalidate();
        }
    }

    public boolean hasBitmap() {
        return bmp != null;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        computeCrop(w, h);
        if (bmp != null) fit();
    }

    private void computeCrop(int w, int h) {
        float margin = 10f * density;
        float availW = Math.max(1f, w - 2f * margin);
        float availH = Math.max(1f, h - 2f * margin);
        float cw = availW;
        float ch = cw / aspect;
        if (ch > availH) {
            ch = availH;
            cw = ch * aspect;
        }
        float left = (w - cw) / 2f;
        float top = (h - ch) / 2f;
        crop.set(left, top, left + cw, top + ch);
    }

    private void fit() {
        if (bmp == null || crop.width() <= 0f) return;
        float bw = bmp.getWidth();
        float bh = bmp.getHeight();
        float s = Math.max(crop.width() / bw, crop.height() / bh);
        baseScale = s;
        minScale = s;
        maxScale = s * 6f;
        matrix.reset();
        matrix.postScale(s, s);
        matrix.postTranslate(crop.centerX() - bw * s / 2f, crop.centerY() - bh * s / 2f);
        clampTranslate();
    }

    private float currentScale() {
        matrix.getValues(mv);
        return mv[Matrix.MSCALE_X];
    }

    private void clampTranslate() {
        if (bmp == null) return;
        matrix.getValues(mv);
        float s = mv[Matrix.MSCALE_X];
        float bw = bmp.getWidth() * s;
        float bh = bmp.getHeight() * s;
        float tx = mv[Matrix.MTRANS_X];
        float ty = mv[Matrix.MTRANS_Y];
        if (bw <= crop.width()) tx = crop.centerX() - bw / 2f;
        else tx = Math.max(crop.right - bw, Math.min(crop.left, tx));
        if (bh <= crop.height()) ty = crop.centerY() - bh / 2f;
        else ty = Math.max(crop.bottom - bh, Math.min(crop.top, ty));
        mv[Matrix.MTRANS_X] = tx;
        mv[Matrix.MTRANS_Y] = ty;
        matrix.setValues(mv);
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (bmp == null) return false;
        sgd.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                activePointerId = e.getPointerId(0);
                lastX = e.getX();
                lastY = e.getY();
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                activePointerId = e.getPointerId(e.getActionIndex());
                lastX = e.getX(e.getActionIndex());
                lastY = e.getY(e.getActionIndex());
                break;
            case MotionEvent.ACTION_MOVE:
                if (!sgd.isInProgress() && e.getPointerCount() == 1) {
                    int idx = e.findPointerIndex(activePointerId);
                    if (idx >= 0) {
                        float x = e.getX(idx);
                        float y = e.getY(idx);
                        matrix.postTranslate(x - lastX, y - lastY);
                        clampTranslate();
                        invalidate();
                        lastX = x;
                        lastY = y;
                    }
                }
                break;
            case MotionEvent.ACTION_POINTER_UP: {
                int up = e.getActionIndex();
                int count = e.getPointerCount();
                int newIdx = up == 0 ? 1 : 0;
                if (newIdx < count) {
                    activePointerId = e.getPointerId(newIdx);
                    lastX = e.getX(newIdx);
                    lastY = e.getY(newIdx);
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                activePointerId = -1;
                break;
        }
        return true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(0xFF0B0F16);
        if (bmp != null) {
            canvas.drawBitmap(bmp, matrix, bmpPaint);
        }
        // 框外遮罩
        if (crop.width() > 0f) {
            int w = getWidth();
            int h = getHeight();
            canvas.drawRect(0, 0, w, crop.top, dimPaint);
            canvas.drawRect(0, crop.bottom, w, h, dimPaint);
            canvas.drawRect(0, crop.top, crop.left, crop.bottom, dimPaint);
            canvas.drawRect(crop.right, crop.top, w, crop.bottom, dimPaint);
            // 三分参考线
            float cw = crop.width() / 3f;
            float ch = crop.height() / 3f;
            canvas.drawLine(crop.left + cw, crop.top, crop.left + cw, crop.bottom, gridPaint);
            canvas.drawLine(crop.left + cw * 2f, crop.top, crop.left + cw * 2f, crop.bottom, gridPaint);
            canvas.drawLine(crop.left, crop.top + ch, crop.right, crop.top + ch, gridPaint);
            canvas.drawLine(crop.left, crop.top + ch * 2f, crop.right, crop.top + ch * 2f, gridPaint);
            // 边框
            canvas.drawRect(crop, borderPaint);
        }
    }

    /** 按裁剪框从原图取出并缩放到目标宽度(适配展示区比例), 失败返回 null。 */
    public Bitmap getCroppedBitmap(int targetWidth) {
        if (bmp == null || crop.width() <= 0f) return null;
        try {
            matrix.getValues(mv);
            float s = mv[Matrix.MSCALE_X];
            float tx = mv[Matrix.MTRANS_X];
            float ty = mv[Matrix.MTRANS_Y];
            if (s <= 0f) return null;
            float x0 = (crop.left - tx) / s;
            float y0 = (crop.top - ty) / s;
            float x1 = (crop.right - tx) / s;
            float y1 = (crop.bottom - ty) / s;
            int bw = bmp.getWidth();
            int bh = bmp.getHeight();
            int ix = Math.max(0, (int) Math.floor(x0 + 0.5f));
            int iy = Math.max(0, (int) Math.floor(y0 + 0.5f));
            int iw = Math.round(x1 - x0);
            int ih = Math.round(y1 - y0);
            if (ix + iw > bw) iw = bw - ix;
            if (iy + ih > bh) ih = bh - iy;
            if (iw <= 0 || ih <= 0) return null;
            Bitmap sub = Bitmap.createBitmap(bmp, ix, iy, iw, ih);
            int outW = Math.min(Math.max(320, targetWidth), iw);
            int outH = Math.max(1, Math.round(outW / aspect));
            Bitmap scaled = Bitmap.createScaledBitmap(sub, outW, outH, true);
            if (scaled != sub) sub.recycle();
            return scaled;
        } catch (Throwable t) {
            return null;
        }
    }
}
