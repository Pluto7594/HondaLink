package com.workbuddy.hondalink.phone;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * 核心展示区图片自定义裁剪页:
 *  - 从相册选图后进入本页, 裁剪框宽高比 = 主界面续航核心区实际宽高比(EXTRA_ASPECT);
 *  - 拖动 / 缩放选择区域, 点"完成"输出 1080px 宽(按比例) JPEG 到 EXTRA_OUT 指定路径;
 *  - 结果通过 RESULT_OK 返回, 由 MainActivity 记录并加载。
 */
public class CropActivity extends Activity {
    public static final String EXTRA_URI = "uri";
    public static final String EXTRA_ASPECT = "aspect";
    public static final String EXTRA_OUT = "out";

    private static final int MAX_SRC_SIDE = 1600;
    private static final int OUT_WIDTH = 1080;

    private CropView cropView;
    private TextView tvLoading;
    private Bitmap bmp;
    private String outPath;
    private boolean saving = false;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_crop);

        cropView = (CropView) findViewById(R.id.crop_view);
        tvLoading = (TextView) findViewById(R.id.tv_crop_loading);

        float aspect = getIntent().getFloatExtra(EXTRA_ASPECT, 0f);
        if (aspect <= 0f) aspect = 1.8f;
        cropView.setAspect(aspect);
        outPath = getIntent().getStringExtra(EXTRA_OUT);
        if (outPath == null || outPath.length() == 0) {
            outPath = new File(getFilesDir(), "core_custom.jpg").getAbsolutePath();
        }
        final String uriStr = getIntent().getStringExtra(EXTRA_URI);

        findViewById(R.id.btn_crop_cancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setResult(RESULT_CANCELED);
                finish();
            }
        });
        findViewById(R.id.btn_crop_reset).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cropView.reset();
            }
        });
        findViewById(R.id.btn_crop_done).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finishCrop();
            }
        });

        if (uriStr == null || uriStr.length() == 0) {
            Toast.makeText(this, "未收到图片，请重新选择", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        new Thread(new Runnable() {
            @Override
            public void run() {
                final Bitmap loaded = decode(Uri.parse(uriStr));
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        if (loaded == null) {
                            Toast.makeText(CropActivity.this, "图片读取失败，请换一张图片重试", Toast.LENGTH_LONG).show();
                            finish();
                            return;
                        }
                        bmp = loaded;
                        tvLoading.setVisibility(View.GONE);
                        cropView.setBitmap(bmp);
                    }
                });
            }
        }, "hhl-crop-load").start();
    }

    private Bitmap decode(Uri uri) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            InputStream ins = getContentResolver().openInputStream(uri);
            if (ins == null) return null;
            try {
                BitmapFactory.decodeStream(ins, null, bounds);
            } finally {
                try { ins.close(); } catch (Throwable ignored) {}
            }
            int w = bounds.outWidth;
            int h = bounds.outHeight;
            if (w <= 0 || h <= 0) return null;
            int sample = 1;
            while (Math.max(w, h) / (sample * 2) >= MAX_SRC_SIDE) sample *= 2;
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = sample;
            opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
            InputStream ins2 = getContentResolver().openInputStream(uri);
            if (ins2 == null) return null;
            Bitmap b;
            try {
                b = BitmapFactory.decodeStream(ins2, null, opt);
            } finally {
                try { ins2.close(); } catch (Throwable ignored) {}
            }
            if (b == null) return null;
            return applyExif(uri, b);
        } catch (Throwable t) {
            return null;
        }
    }

    /** API 24+ 读取 EXIF 方向并旋转, 避免竖拍照片裁剪时方向错乱。 */
    private Bitmap applyExif(Uri uri, Bitmap b) {
        if (Build.VERSION.SDK_INT < 24) return b;
        try {
            InputStream is = getContentResolver().openInputStream(uri);
            if (is == null) return b;
            int orientation;
            try {
                ExifInterface ex = new ExifInterface(is);
                orientation = ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            } finally {
                try { is.close(); } catch (Throwable ignored) {}
            }
            Matrix m = new Matrix();
            switch (orientation) {
                case ExifInterface.ORIENTATION_ROTATE_90: m.postRotate(90); break;
                case ExifInterface.ORIENTATION_ROTATE_180: m.postRotate(180); break;
                case ExifInterface.ORIENTATION_ROTATE_270: m.postRotate(270); break;
                case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: m.postScale(-1f, 1f); break;
                case ExifInterface.ORIENTATION_FLIP_VERTICAL: m.postScale(1f, -1f); break;
                case ExifInterface.ORIENTATION_TRANSPOSE: m.postRotate(90); m.postScale(-1f, 1f); break;
                case ExifInterface.ORIENTATION_TRANSVERSE: m.postRotate(270); m.postScale(-1f, 1f); break;
                default: return b;
            }
            Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            if (r != b) b.recycle();
            return r;
        } catch (Throwable t) {
            return b;
        }
    }

    private void finishCrop() {
        if (saving) return;
        if (bmp == null || !cropView.hasBitmap()) {
            Toast.makeText(this, "图片尚未加载完成", Toast.LENGTH_SHORT).show();
            return;
        }
        saving = true;
        final Bitmap out = cropView.getCroppedBitmap(OUT_WIDTH);
        if (out == null) {
            saving = false;
            Toast.makeText(this, "裁剪失败，请调整后重试", Toast.LENGTH_SHORT).show();
            return;
        }
        final String path = outPath;
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                try {
                    File f = new File(path);
                    File parent = f.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    File tmp = new File(path + ".tmp");
                    FileOutputStream fos = new FileOutputStream(tmp);
                    try {
                        ok = out.compress(Bitmap.CompressFormat.JPEG, 92, fos);
                        fos.flush();
                    } finally {
                        try { fos.close(); } catch (Throwable ignored) {}
                    }
                    if (ok) {
                        if (f.exists()) f.delete();
                        ok = tmp.renameTo(f);
                        if (!ok) {
                            // 重命名失败时退回直接写目标文件
                            FileOutputStream fos2 = new FileOutputStream(f);
                            try {
                                ok = out.compress(Bitmap.CompressFormat.JPEG, 92, fos2);
                            } finally {
                                try { fos2.close(); } catch (Throwable ignored) {}
                            }
                            tmp.delete();
                        }
                    } else {
                        tmp.delete();
                    }
                } catch (Throwable t) {
                    ok = false;
                }
                final boolean success = ok;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        saving = false;
                        if (success) {
                            Intent r = new Intent();
                            r.putExtra(EXTRA_OUT, path);
                            setResult(RESULT_OK, r);
                            finish();
                        } else {
                            Toast.makeText(CropActivity.this, "保存裁剪图片失败", Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        }, "hhl-crop-save").start();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacksAndMessages(null);
    }
}
