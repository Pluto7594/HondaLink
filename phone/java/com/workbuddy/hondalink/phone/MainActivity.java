package com.workbuddy.hondalink.phone;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.ColorDrawable;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 手机端主界面:
 *  - 顶部三个页签: 实时仪表 / 匹配车机 / 显示设置;
 *  - 实时仪表: 顶部续航里程核心展示区(可换图, 支持自定义裁剪) + 两列仪表卡片网格 + 停车地点定位;
 *  - 停车定位与车机数据同步: 车机在线时随数据包刷新, 离线时停止刷新保留最后位置;
 *  - 显示设置: 勾选主界面要显示的卡片项、核心区图片(裁剪)、关于与免责声明(个人开发者-Pluto);
 *  - 数据来自 LinkService 写入的 {@link LinkState}; 4s 无包判离线, 保留最后接收到的数据展示。
 */
public class MainActivity extends Activity implements LocationListener {
    private static final int REQ_PICK_IMAGE = 101;
    private static final int REQ_LOC_PERM = 102;
    private static final int REQ_CROP_IMAGE = 103;

    private static final int TAB_METER = 0;
    private static final int TAB_PAIR = 1;
    private static final int TAB_SETTINGS = 2;

    // ------------------------------------------------------------------ 卡片定义

    private static final class CardDef {
        final String key;
        final String label;
        final String unit;

        CardDef(String key, String label, String unit) {
            this.key = key;
            this.label = label;
            this.unit = unit;
        }
    }

    private static final class CardView {
        final CardDef def;
        final View root;
        final TextView label;
        final TextView value;
        final TextView unit;

        CardView(CardDef def, View root) {
            this.def = def;
            this.root = root;
            this.label = (TextView) root.findViewById(R.id.card_label);
            this.value = (TextView) root.findViewById(R.id.card_value);
            this.unit = (TextView) root.findViewById(R.id.card_unit);
        }
    }

    private static final CardDef[] CARD_DEFS = {
            new CardDef("speed", "车速", "km/h"),
            new CardDef("voltage", "电瓶电压", "V"),
            new CardDef("coolant", "冷却液温度", "°C"),
            new CardDef("avgf", "平均油耗", "L/100km"),
            new CardDef("avgfa", "平均油耗 A", "L/100km"),
            new CardDef("dte", "续航里程", "km"),
            new CardDef("trip", "小计里程 A", "km"),
            new CardDef("session", "本次行驶距离", "km"),
            new CardDef("gps", "GPS 状态", ""),
            new CardDef("bearing", "方位角", ""),
            new CardDef("odo", "总行驶里程", "km"),
    };

    private final List<CardView> cards = new ArrayList<CardView>();

    // ------------------------------------------------------------------ 视图

    private ScrollView svMeter;
    private ScrollView svPair;
    private ScrollView svSettings;
    private FrameLayout coreWrap;
    private ImageView imgCore;
    private TextView tvCoreValue;
    private TextView tvCoreUnit;
    private TextView tvCoreStatus;
    private TextView tvCoreImgState;
    private TextView tvOdoSetting;

    private TextView tvStatus;
    private TextView tvDevice;
    private TextView tvUpdated;
    private TextView tvPair;

    private TextView tvLocAddr;
    private TextView tvLocDetail;
    private TextView tvLocCoord;
    private TextView tvLocSync;

    private boolean resumed = false;
    private int tab = TAB_METER;
    private final Handler ui = new Handler();
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private double curLat = Double.NaN;
    private double curLon = Double.NaN;
    private boolean waitingFix = false;
    private boolean locListening = false;
    private boolean locPermAsked = false;
    private long lastLocReqEl = 0L;
    private long lastLocSeq = Long.MIN_VALUE;
    private double geoLat = Double.NaN;
    private double geoLon = Double.NaN;
    private long lastGeoEl = 0L;

    private final Runnable renderer = new Runnable() {
        @Override
        public void run() {
            render();
            if (resumed) ui.postDelayed(this, 300L);
        }
    };

    // ------------------------------------------------------------------ 生命周期

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!Store.isPaired(this)) {
            goPair();
            return;
        }
        setContentView(R.layout.activity_main);
        if (LinkState.tripKm == 0d) LinkState.tripKm = Store.tripKm(this);

        svMeter = (ScrollView) findViewById(R.id.sv_meter);
        svPair = (ScrollView) findViewById(R.id.sv_pair);
        svSettings = (ScrollView) findViewById(R.id.sv_settings);
        coreWrap = (FrameLayout) findViewById(R.id.core_wrap);
        imgCore = (ImageView) findViewById(R.id.img_core);
        tvCoreValue = (TextView) findViewById(R.id.tv_core_value);
        tvCoreUnit = (TextView) findViewById(R.id.tv_core_unit);
        tvCoreStatus = (TextView) findViewById(R.id.tv_core_status);
        tvCoreImgState = (TextView) findViewById(R.id.tv_core_img_state);
        tvOdoSetting = (TextView) findViewById(R.id.tv_odo_setting);
        tvStatus = (TextView) findViewById(R.id.tv_status);
        tvDevice = (TextView) findViewById(R.id.tv_device);
        tvUpdated = (TextView) findViewById(R.id.tv_updated);
        tvPair = (TextView) findViewById(R.id.tv_pair);
        tvLocAddr = (TextView) findViewById(R.id.tv_loc_addr);
        tvLocDetail = (TextView) findViewById(R.id.tv_loc_detail);
        tvLocCoord = (TextView) findViewById(R.id.tv_loc_coord);
        tvLocSync = (TextView) findViewById(R.id.tv_loc_sync);

        tvDevice.setText("车机：" + Store.headName(this) + "  ·  " + Store.headId(this));
        tvPair.setText("车机 " + Store.headName(this) + "（" + Store.headId(this) + "） · IP " + Store.headIp(this)
                + "\n手机 " + Store.phoneId(this) + " · 本机 IP " + NetUtils.localIp(this));

        // Tab 切换
        int[] tabIds = {R.id.tab_meter, R.id.tab_pair, R.id.tab_settings};
        for (int i = 0; i < tabIds.length; i++) {
            final int idx = i;
            findViewById(tabIds[i]).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showTab(idx);
                }
            });
        }

        // 核心区圆角裁剪 (API 21+)
        if (Build.VERSION.SDK_INT >= 21) {
            coreWrap.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(16));
                }
            });
            coreWrap.setClipToOutline(true);
        }

        buildCards();
        buildSettings();
        loadCoreImage();
        initLocationUi();
        applyCardVisibility();
        showTab(TAB_METER);

        Button btnUnpair = (Button) findViewById(R.id.btn_unpair);
        btnUnpair.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmUnpair();
            }
        });

        Button btnKeep = (Button) findViewById(R.id.btn_keepalive);
        if (btnKeep != null) btnKeep.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openKeepAliveSettings();
            }
        });

        LinkService.start(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (tvStatus == null) return;
        resumed = true;
        ui.removeCallbacks(renderer);
        ui.post(renderer);
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        ui.removeCallbacks(renderer);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        stopLocate();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ Tab

    private void showTab(int idx) {
        tab = idx;
        svMeter.setVisibility(idx == TAB_METER ? View.VISIBLE : View.GONE);
        svPair.setVisibility(idx == TAB_PAIR ? View.VISIBLE : View.GONE);
        svSettings.setVisibility(idx == TAB_SETTINGS ? View.VISIBLE : View.GONE);

        int[] tabIds = {R.id.tab_meter, R.id.tab_pair, R.id.tab_settings};
        for (int i = 0; i < tabIds.length; i++) {
            TextView t = (TextView) findViewById(tabIds[i]);
            boolean on = i == idx;
            t.setBackgroundResource(on ? R.drawable.bg_tab_on : R.drawable.bg_tab_off);
            t.setTextColor(on ? 0xFF1A1305 : 0xFFF2F5FA);
        }
        if (idx == TAB_METER) render();
    }

    private void goPair() {
        startActivity(new Intent(this, PairActivity.class));
        finish();
    }

    private void confirmUnpair() {
        new AlertDialog.Builder(this)
                .setTitle("解除配对")
                .setMessage("仅清除手机端的配对信息并停止接收。车机端仍保留旧配对，如需重新配对，请先在车机端清除本应用数据后再连接。")
                .setNegativeButton("取消", null)
                .setPositiveButton("解除配对", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        LinkService.stop(MainActivity.this);
                        Store.clearPair(MainActivity.this);
                        LinkState.reset();
                        goPair();
                    }
                })
                .show();
    }

    // ------------------------------------------------------------------ 卡片网格

    private void buildCards() {
        LayoutInflater inf = LayoutInflater.from(this);
        ViewGroup grid = (ViewGroup) findViewById(R.id.grid_container);
        for (CardDef def : CARD_DEFS) {
            View root = inf.inflate(R.layout.item_card, grid, false);
            CardView cv = new CardView(def, root);
            cv.label.setText(def.label);
            cv.unit.setText(def.unit);
            cv.value.setText("——");
            if ("odo".equals(def.key)) {
                root.setClickable(true);
                root.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showOdoDialog();
                    }
                });
            }
            cards.add(cv);
        }
        rebuildGrid();
    }

    /** 按显示设置重排两列网格; 隐藏项不占位, 奇数个时右侧补空位保持半宽。 */
    private void rebuildGrid() {
        ViewGroup grid = (ViewGroup) findViewById(R.id.grid_container);
        if (grid == null) return;
        grid.removeAllViews();
        LinearLayout row = null;
        int col = 0;
        for (CardView cv : cards) {
            boolean show = Store.show(this, cv.def.key);
            if (!show) continue;
            if (row == null) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                grid.addView(row);
            }
            if (cv.root.getParent() instanceof ViewGroup) {
                ((ViewGroup) cv.root.getParent()).removeView(cv.root);
            }
            row.addView(cv.root);
            col++;
            if (col == 2) {
                row = null;
                col = 0;
            }
        }
        if (row != null && col == 1) {
            View spacer = new View(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1f);
            lp.setMargins(dp(4), 0, dp(4), 0);
            row.addView(spacer, lp);
        }
    }

    private void applyCardVisibility() {
        render();
    }

    // ------------------------------------------------------------------ 显示设置

    private void buildSettings() {
        LinearLayout box = (LinearLayout) findViewById(R.id.settings_container);
        box.removeAllViews();
        for (int i = 0; i < cards.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            box.addView(row);
            addSettingCheck(row, cards.get(i));
            if (i + 1 < cards.size()) addSettingCheck(row, cards.get(i + 1));
            else {
                View spacer = new View(this);
                row.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
            }
        }

        findViewById(R.id.btn_pick_core).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickCoreImage();
            }
        });
        findViewById(R.id.btn_reset_core).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Store.setCoreImgUri(MainActivity.this, "");
                Store.setCoreImgPath(MainActivity.this, "");
                loadCoreImage();
                Toast.makeText(MainActivity.this, "已恢复默认图片", Toast.LENGTH_SHORT).show();
            }
        });
        // 总行驶里程手动校准入口(位于“核心展示区图片”与“关于”之间)
        View btnOdoSetting = findViewById(R.id.btn_odo_setting);
        if (btnOdoSetting != null) btnOdoSetting.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showOdoDialog();
            }
        });
    }

    private void addSettingCheck(LinearLayout row, final CardView cv) {
        CheckBox cb = new CheckBox(this);
        cb.setText(cv.def.label);
        cb.setTextColor(0xFFF2F5FA);
        cb.setTextSize(14f);
        cb.setPadding(0, dp(8), 0, dp(8));
        cb.setButtonTintList(getResources().getColorStateList(R.color.checkbox_tint));
        cb.setChecked(Store.show(this, cv.def.key));
        cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                Store.setShow(MainActivity.this, cv.def.key, isChecked);
                rebuildGrid();
                render();
            }
        });
        row.addView(cb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    }

    // ------------------------------------------------------------------ 核心展示区图片

    private void pickCoreImage() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("image/*");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, REQ_PICK_IMAGE);
        } catch (Throwable t) {
            // 回退到旧式图库选择
            try {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.setType("image/*");
                startActivityForResult(Intent.createChooser(i, "选择核心区背景图片"), REQ_PICK_IMAGE);
            } catch (Throwable t2) {
                Toast.makeText(this, "无法打开相册：" + t2, Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_IMAGE) {
            if (resultCode != RESULT_OK) return;
            Uri uri = data != null ? data.getData() : null;
            if (uri == null) {
                Toast.makeText(this, "未获取到所选图片，请重新选择", Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Throwable ignored) {}
            startCrop(uri);
            return;
        }
        if (requestCode == REQ_CROP_IMAGE) {
            if (resultCode != RESULT_OK) return;
            String path = data != null ? data.getStringExtra(CropActivity.EXTRA_OUT) : null;
            if (path == null || path.length() == 0) path = coreImageFile().getAbsolutePath();
            if (!new File(path).exists()) {
                Toast.makeText(this, "裁剪图片保存失败，请重试", Toast.LENGTH_SHORT).show();
                return;
            }
            Store.setCoreImgPath(this, path);
            Store.setCoreImgUri(this, "");
            loadCoreImage();
            Toast.makeText(this, "核心区图片已更新", Toast.LENGTH_SHORT).show();
        }
    }

    private File coreImageFile() {
        return new File(getFilesDir(), "core_custom.jpg");
    }

    /** 按核心展示区实际宽高比打开裁剪页。 */
    private void startCrop(Uri uri) {
        int cw = coreWrap != null ? coreWrap.getWidth() : 0;
        int ch = coreWrap != null ? coreWrap.getHeight() : 0;
        if (cw <= 0 || ch <= 0) {
            cw = getResources().getDisplayMetrics().widthPixels - dp(24);
            ch = dp(200);
        }
        float aspect = cw / (float) ch;
        if (aspect < 0.6f) aspect = 0.6f;
        if (aspect > 4.0f) aspect = 4.0f;
        Intent i = new Intent(this, CropActivity.class);
        i.putExtra(CropActivity.EXTRA_URI, uri.toString());
        i.putExtra(CropActivity.EXTRA_ASPECT, aspect);
        i.putExtra(CropActivity.EXTRA_OUT, coreImageFile().getAbsolutePath());
        try {
            startActivityForResult(i, REQ_CROP_IMAGE);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开裁剪页：" + t.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
        }
    }

    private void loadCoreImage() {
        // 1) 裁剪后的私有图片文件(当前流程) 2) 旧版持久化 URI 3) 默认图
        String path = Store.coreImgPath(this);
        String uri = Store.coreImgUri(this);
        Bitmap bmp = null;
        boolean custom = false;
        if (path != null && path.length() > 0) {
            File f = new File(path);
            if (f.exists()) {
                try { bmp = decodeSampledFile(f, 1200); } catch (Throwable ignored) {}
            }
        }
        if (bmp == null && uri != null && uri.length() > 0) {
            try { bmp = decodeSampled(Uri.parse(uri), 1000); } catch (Throwable ignored) {}
        }
        if (bmp != null) {
            custom = true;
            imgCore.setImageBitmap(bmp);
            if (tvCoreImgState != null) tvCoreImgState.setText("当前：自定义图片（已按展示区比例裁剪）");
        } else {
            imgCore.setImageResource(R.drawable.core_default);
            if (tvCoreImgState != null) {
                boolean had = (path != null && path.length() > 0) || (uri != null && uri.length() > 0);
                tvCoreImgState.setText(had
                        ? "当前：默认图片（上次选择的图片无法读取，请重新选择）"
                        : "当前：默认图片");
            }
        }
        if (!custom) {
            // 清理失效引用, 避免每次启动都尝试读取坏图
            if (path != null && path.length() > 0 && !new File(path).exists()) Store.setCoreImgPath(this, "");
        }
    }

    private Bitmap decodeSampledFile(File f, int targetW) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
        int w = bounds.outWidth;
        int h = bounds.outHeight;
        if (w <= 0 || h <= 0) return null;
        int sample = 1;
        while (w / (sample * 2) >= targetW) sample *= 2;
        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inSampleSize = sample;
        opt.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeFile(f.getAbsolutePath(), opt);
    }

    private Bitmap decodeSampled(Uri uri, int targetW) throws Exception {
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
        while (w / (sample * 2) >= targetW) sample *= 2;
        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inSampleSize = sample;
        opt.inPreferredConfig = Bitmap.Config.RGB_565;
        InputStream ins2 = getContentResolver().openInputStream(uri);
        if (ins2 == null) return null;
        try {
            return BitmapFactory.decodeStream(ins2, null, opt);
        } finally {
            try { ins2.close(); } catch (Throwable ignored) {}
        }
    }

    // ------------------------------------------------------------------ 总行驶里程校正弹窗

    private void showOdoDialog() {
        View v = LayoutInflater.from(this).inflate(R.layout.dialog_odo, null);
        final EditText et = (EditText) v.findViewById(R.id.et_odo);
        et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);

        boolean inited = Store.odoInited(this);
        double curTotal = inited ? Store.odoBaseKm(this) + LinkState.tripKm : Double.NaN;
        et.setHint("当前仪表总里程 km（当前 " + (inited ? fmt1(curTotal) : "——") + "）");

        final AlertDialog dlg = new AlertDialog.Builder(this).setView(v).create();
        v.findViewById(R.id.btn_odo_cancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                dlg.dismiss();
            }
        });
        v.findViewById(R.id.btn_odo_ok).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                String s = et.getText().toString().trim();
                double val;
                try {
                    val = Double.parseDouble(s);
                } catch (Throwable t) {
                    Toast.makeText(MainActivity.this, "请输入有效的里程数值", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (!(val >= 0) || val > 9999999d) {
                    Toast.makeText(MainActivity.this, "里程超出范围（0 ~ 9999999 km）", Toast.LENGTH_SHORT).show();
                    return;
                }
                Store.setOdoNow(MainActivity.this, val, LinkState.tripKm);
                Toast.makeText(MainActivity.this, "总行驶里程已校正为 " + fmt1(val) + " km", Toast.LENGTH_SHORT).show();
                dlg.dismiss();
                render();
            }
        });

        dlg.show();
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.88f);
            w.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    // ------------------------------------------------------------------ 停车定位

    private void initLocationUi() {
        String[] loc = Store.loadLocation(this);
        if (loc != null) {
            try {
                showLocation(Double.parseDouble(loc[0]), Double.parseDouble(loc[1]),
                        Float.parseFloat(loc[2]), Long.parseLong(loc[3]), loc[4], loc[5]);
            } catch (Throwable ignored) {}
        } else {
            tvLocAddr.setText("尚未获取位置");
            tvLocDetail.setText("车机在线后，定位将随车机数据自动刷新");
            tvLocCoord.setText("");
        }

        findViewById(R.id.btn_loc_refresh).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!isLiveNow()) {
                    Toast.makeText(MainActivity.this, "车机离线，定位已停止刷新，保留最后一次位置", Toast.LENGTH_LONG).show();
                    return;
                }
                lastLocReqEl = 0L;
                autoLocate(true);
            }
        });
        findViewById(R.id.btn_loc_open).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openInAmap();
            }
        });
    }

    private boolean hasLocPermission() {
        if (Build.VERSION.SDK_INT < 23) return true;
        return checkCallingOrSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkCallingOrSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean isLiveNow() {
        return LinkState.lastPacketElapsed > 0L
                && (SystemClock.elapsedRealtime() - LinkState.lastPacketElapsed) < Protocol.STALE_MS;
    }

    /** 车机在线时随数据刷新的定位请求(manual=false 时不弹任何提示)。 */
    private void autoLocate(boolean manual) {
        if (!hasLocPermission()) {
            if (!locPermAsked && Build.VERSION.SDK_INT >= 23) {
                locPermAsked = true;
                requestPermissions(new String[]{
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                }, REQ_LOC_PERM);
            }
            return;
        }
        LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        if (lm == null) {
            if (manual) Toast.makeText(this, "系统定位服务不可用", Toast.LENGTH_SHORT).show();
            return;
        }
        // 先用系统已有定位刷新界面
        Location best = null;
        try {
            for (String p : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(p);
                if (l == null) continue;
                if (best == null || l.getTime() > best.getTime()) best = l;
            }
        } catch (Throwable ignored) {}
        if (best != null) applyLocation(best);
        if (best != null && System.currentTimeMillis() - best.getTime() < 1500L) return;
        String provider = null;
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) provider = LocationManager.GPS_PROVIDER;
            else if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) provider = LocationManager.NETWORK_PROVIDER;
        } catch (Throwable ignored) {}
        if (provider == null) {
            if (manual) {
                Toast.makeText(MainActivity.this, best != null ? "已显示上次定位；请开启手机定位以刷新" : "请先开启手机定位（GPS）", Toast.LENGTH_LONG).show();
            }
            return;
        }
        try {
            locListening = true;
            waitingFix = true;
            lm.requestSingleUpdate(provider, this, Looper.getMainLooper());
            if (manual) Toast.makeText(this, "正在刷新定位…", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            if (manual) Toast.makeText(this, "定位失败：" + t, Toast.LENGTH_SHORT).show();
        }
    }

    /** 车机离线: 停止定位监听, 保留最后一次位置。 */
    private void stopLocate() {
        waitingFix = false;
        if (!locListening) return;
        locListening = false;
        try {
            LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
            if (lm != null) lm.removeUpdates(this);
        } catch (Throwable ignored) {}
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_LOC_PERM) return;
        boolean ok = false;
        for (int g : grantResults) if (g == PackageManager.PERMISSION_GRANTED) ok = true;
        if (ok) {
            if (isLiveNow()) autoLocate(true);
        } else {
            Toast.makeText(this, "未授予定位权限，无法获取停车地点", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onLocationChanged(Location location) {
        if (location == null) return;
        waitingFix = false;
        // 车机已离线: 丢弃迟到的定位结果, 不刷新定位信息
        if (!isLiveNow()) return;
        applyLocation(location);
    }

    @Override
    public void onStatusChanged(String provider, int status, Bundle extras) {}

    @Override
    public void onProviderEnabled(String provider) {}

    @Override
    public void onProviderDisabled(String provider) {}

    private void applyLocation(final Location l) {
        final double lat = l.getLatitude();
        final double lon = l.getLongitude();
        final float acc = l.getAccuracy();
        final long ts = l.getTime() > 0 ? l.getTime() : System.currentTimeMillis();
        if (Double.isNaN(lat) || Double.isNaN(lon)) return;
        curLat = lat;
        curLon = lon;
        String[] old = Store.loadLocation(this);
        final String addr = old != null ? old[4] : "";
        final String detail = old != null ? old[5] : "";
        showLocation(lat, lon, acc, ts, addr, detail);
        Store.saveLocation(this, lat, lon, acc, ts, addr, detail);

        // 反向地理编码节流: 地址为空 / 移动超过 25m / 超过 120s 才重新请求
        final long now = System.currentTimeMillis();
        double dist = Double.MAX_VALUE;
        if (!Double.isNaN(geoLat)) {
            float[] r = new float[1];
            Location.distanceBetween(geoLat, geoLon, lat, lon, r);
            dist = r[0];
        }
        boolean needGeo = addr.length() == 0 || dist > 25.0 || (now - lastGeoEl > 120000L);
        if (!needGeo) return;
        geoLat = lat;
        geoLon = lon;
        lastGeoEl = now;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String f1;
                final String f2;
                String l1 = "";
                String l2 = "";
                try {
                    if (Geocoder.isPresent()) {
                        Geocoder g = new Geocoder(MainActivity.this, Locale.CHINA);
                        List<Address> list = g.getFromLocation(lat, lon, 1);
                        if (list != null && !list.isEmpty()) {
                            Address a = list.get(0);
                            String city = a.getLocality() != null ? a.getLocality() : a.getSubAdminArea();
                            String district = a.getSubLocality() != null ? a.getSubLocality() : a.getSubAdminArea();
                            l1 = joinAddr(a.getAdminArea(), city, district);
                            l2 = a.getAddressLine(0);
                            if (l2 == null || l2.length() == 0) {
                                l2 = joinAddr(a.getThoroughfare(), a.getSubThoroughfare(), a.getFeatureName());
                            }
                        }
                    }
                } catch (Throwable ignored) {}
                f1 = l1;
                f2 = l2;
                // 以最新的定位点为准写入地址; 期间若无新定位覆盖则保存
                if (geoLat == lat && geoLon == lon) {
                    Store.saveLocation(MainActivity.this, lat, lon, acc, ts, f1, f2);
                    lastGeoEl = System.currentTimeMillis();
                }
                final boolean hasAddr = f1.length() > 0 || f2.length() > 0;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isLiveNow()) return;
                        if (Math.abs(curLat - lat) > 1e-7 || Math.abs(curLon - lon) > 1e-7) return;
                        showLocation(lat, lon, acc, ts, f1, f2);
                        if (!hasAddr && "".equals(f2)) {
                            tvLocDetail.setText("系统地理编码无结果（可能无网络或设备不支持）");
                        }
                    }
                });
            }
        }, "hhl-geocode").start();
    }

    private static String joinAddr(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p == null) continue;
            p = p.trim();
            if (p.length() == 0) continue;
            if (sb.indexOf(p) >= 0) continue;
            if (sb.length() > 0) sb.append(" · ");
            sb.append(p);
        }
        return sb.toString();
    }

    private void showLocation(double lat, double lon, float acc, long ts, String addr, String detail) {
        if (Double.isNaN(lat) || Double.isNaN(lon)) return;
        curLat = lat;
        curLon = lon;
        if (addr != null) {
            if (addr.length() > 0) tvLocAddr.setText(addr);
            else {
                String cur = tvLocAddr.getText().toString();
                if (cur.length() == 0 || "尚未获取位置".equals(cur)) tvLocAddr.setText("已获取坐标");
            }
        }
        if (detail != null) tvLocDetail.setText(detail);
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US, "%.5f, %.5f", lat, lon));
        if (acc > 0) sb.append(String.format(Locale.US, " · 精度 %.0fm", acc));
        if (ts > 0) sb.append(" · 定位时间 ").append(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(ts)));
        tvLocCoord.setText(sb.toString());
    }

    /** 打开系统电池优化白名单设置, 降低后台接收服务被系统清理的概率。 */
    private void openKeepAliveSettings() {
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
                    Toast.makeText(this, "已在电池优化白名单中，后台可常驻接收", Toast.LENGTH_SHORT).show();
                }
            }
        } catch (Throwable ignored) {}
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
            return;
        } catch (Throwable ignored) {}
        try {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开电池优化设置，请在系统设置中手动将本应用设为允许后台运行", Toast.LENGTH_LONG).show();
        }
    }

    private void openInAmap() {
        double lat = curLat;
        double lon = curLon;
        if (Double.isNaN(lat) || Double.isNaN(lon)) {
            String[] loc = Store.loadLocation(this);
            if (loc != null) {
                try {
                    lat = Double.parseDouble(loc[0]);
                    lon = Double.parseDouble(loc[1]);
                } catch (Throwable ignored) {}
            }
        }
        if (Double.isNaN(lat) || Double.isNaN(lon)) {
            Toast.makeText(this, "还没有定位信息，请先点击“刷新当前位置”", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            String uri = "androidamap://viewMap?sourceApplication=HondaLink&poiname="
                    + Uri.encode("停车位置")
                    + "&lat=" + lat + "&lon=" + lon + "&dev=0";
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
            i.setPackage("com.autonavi.minimap");
            startActivity(i);
            return;
        } catch (Throwable ignored) {}
        try {
            String geo = "geo:" + lat + "," + lon + "?q=" + lat + "," + lon + "(停车位置)";
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(geo));
            startActivity(Intent.createChooser(i, "打开地图"));
        } catch (Throwable t) {
            Toast.makeText(this, "未找到地图应用", Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------------ 渲染

    private void render() {
        if (tvStatus == null) return;
        long nowEl = SystemClock.elapsedRealtime();
        boolean live = LinkState.lastPacketElapsed > 0L
                && (nowEl - LinkState.lastPacketElapsed) < Protocol.STALE_MS;

        String snap = LinkState.snapshot;
        long wall = LinkState.lastPacketWall;
        if (snap == null || snap.length() == 0) {
            // 服务尚未收到新数据: 回退到上一次持久化的最后快照
            snap = Store.lastJson(this);
            wall = Store.lastTs(this);
        }

        // 核心区在线状态角标
        if (live) {
            tvCoreStatus.setText("● 在线");
            tvCoreStatus.setTextColor(0xFF6FE38F);
        } else if (wall > 0L || (snap != null && snap.length() > 0)) {
            tvCoreStatus.setText("○ 离线 · 最后数据");
            tvCoreStatus.setTextColor(0xFFF6C87A);
        } else {
            tvCoreStatus.setText("○ 等待数据");
            tvCoreStatus.setTextColor(0xFFF6C87A);
        }

        // 匹配车机页签的状态文字(保持原有逻辑)
        if (live) {
            tvStatus.setText("● 在线");
            tvStatus.setTextColor(0xFF34D399);
        } else if (wall > 0L || (snap != null && snap.length() > 0)) {
            tvStatus.setText("○ 车机离线 · 显示最后数据");
            tvStatus.setTextColor(0xFFFBBF24);
        } else {
            tvStatus.setText("○ 等待车机数据…");
            tvStatus.setTextColor(0xFFFBBF24);
        }
        if (wall > 0L) {
            String t = timeFmt.format(new Date(wall));
            if (live) {
                tvUpdated.setText("最后更新 " + t + " · 实时");
            } else {
                long ago = Math.max(0L, System.currentTimeMillis() - wall) / 1000L;
                tvUpdated.setText("最后更新 " + t + " · " + agoText(ago));
            }
        } else {
            tvUpdated.setText("尚未收到车机数据");
        }

        // 定位与车机数据同步: 在线时随数据包刷新(约 3s 一次), 离线时停止刷新并保留最后位置
        if (live) {
            long seqNow = LinkState.lastSeq;
            if ((seqNow != lastLocSeq || nowEl - lastLocReqEl >= 12000L) && nowEl - lastLocReqEl >= 2500L) {
                lastLocSeq = seqNow;
                lastLocReqEl = nowEl;
                autoLocate(false);
            }
        } else {
            stopLocate();
        }
        if (tvLocSync != null) {
            if (live) tvLocSync.setText("定位随车机数据同步刷新 · 车机在线");
            else if (wall > 0L) tvLocSync.setText("车机离线 · 已停止刷新定位，仅保留最后一次位置");
            else tvLocSync.setText("等待车机数据 · 定位随数据同步");
        }

        JSONObject d = null;
        if (snap != null && snap.length() > 0) {
            try { d = new JSONObject(snap); } catch (Throwable ignored) {}
        }

        // 顶部核心区: 续航里程
        if (has(d, "dte")) {
            tvCoreValue.setText(String.valueOf(d.optInt("dte")));
            tvCoreUnit.setText(distUnit(d.optInt("tripU", 0)));
        } else {
            tvCoreValue.setText("--");
            tvCoreUnit.setText(distUnit(d != null ? d.optInt("tripU", 0) : 0));
        }

        // 设置页“总行驶里程”当前值(随校准与本次行驶距离同步)
        if (tvOdoSetting != null) {
            String odoText = Store.odoInited(this)
                    ? "当前：" + fmt1(Store.odoBaseKm(this) + LinkState.tripKm) + " km"
                    : "当前：未设置（仪表显示 ——）";
            if (!odoText.equals(tvOdoSetting.getText().toString())) tvOdoSetting.setText(odoText);
        }

        // 仪表卡片
        for (CardView cv : cards) {
            renderCard(cv, d);
        }
    }

    private void renderCard(CardView cv, JSONObject d) {
        String key = cv.def.key;
        String value = "——";
        String unit = cv.def.unit;
        if ("speed".equals(key)) {
            if (has(d, "spd")) value = String.valueOf(d.optInt("spd"));
            unit = "km/h";
        } else if ("voltage".equals(key)) {
            if (has(d, "volt")) value = String.format(Locale.US, "%.2f", d.optInt("volt") / 100.0);
            unit = "V";
        } else if ("coolant".equals(key)) {
            if (has(d, "cool")) value = String.valueOf(d.optInt("cool"));
            unit = "°C";
        } else if ("avgf".equals(key)) {
            if (has(d, "avgF")) value = fmt1(d.optInt("avgF") / 10.0);
            unit = fuelUnit(d != null ? d.optInt("avgFU", 0) : 0);
        } else if ("avgfa".equals(key)) {
            if (has(d, "avgFA")) value = fmt1(d.optInt("avgFA") / 10.0);
            unit = fuelUnit(d != null ? d.optInt("avgFAU", 0) : 0);
        } else if ("dte".equals(key)) {
            if (has(d, "dte")) value = String.valueOf(d.optInt("dte"));
            unit = distUnit(d != null ? d.optInt("tripU", 0) : 0);
        } else if ("trip".equals(key)) {
            if (has(d, "tripA")) value = String.valueOf(d.optInt("tripA"));
            unit = distUnit(d != null ? d.optInt("tripU", 0) : 0);
        } else if ("session".equals(key)) {
            value = fmt1(LinkState.tripKm);
            unit = "km";
        } else if ("gps".equals(key)) {
            if (has(d, "gps")) value = d.optInt("gps") == 1 ? "已定位" : "未定位";
            unit = "";
        } else if ("bearing".equals(key)) {
            if (has(d, "brg")) value = d.optInt("brg") + "°";
            unit = "";
        } else if ("odo".equals(key)) {
            if (Store.odoInited(this)) value = fmt1(Store.odoBaseKm(this) + LinkState.tripKm);
            unit = "km";
        }
        if (!value.equals(cv.value.getText().toString())) cv.value.setText(value);
        if (!unit.equals(cv.unit.getText().toString())) cv.unit.setText(unit);
    }

    private static boolean has(JSONObject d, String key) {
        return d != null && d.has(key) && !d.isNull(key);
    }

    private static String distUnit(int raw) {
        return raw == 0 ? "km" : "mi";
    }

    private static String fuelUnit(int raw) {
        switch (raw) {
            case 0: return "km/l";
            case 1: return "mpg";
            case 2: return "mpg(UK)";
            default: return "L/100km";
        }
    }

    /** 一位小数。 */
    private static String fmt1(double v) {
        return String.format(Locale.US, "%.1f", v);
    }

    /** 整数不带小数, 否则保留一位小数。 */
    private static String numStr(double v) {
        double r = Math.round(v * 10.0) / 10.0;
        if (Math.abs(r - Math.rint(r)) < 0.0001) return String.valueOf((long) Math.rint(r));
        return String.format(Locale.US, "%.1f", r);
    }

    private static String agoText(long seconds) {
        if (seconds < 60L) return seconds + " 秒前";
        if (seconds < 3600L) return (seconds / 60L) + " 分钟前";
        if (seconds < 86400L) return (seconds / 3600L) + " 小时前";
        return (seconds / 86400L) + " 天前";
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
