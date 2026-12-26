package cn.wangdu.transfer;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.hardware.Camera;
import android.os.Build;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@SuppressWarnings("deprecation")
public final class ScanActivity extends Activity implements SurfaceHolder.Callback {
    private SurfaceView preview;
    private SurfaceHolder surface;
    private Camera camera;
    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private boolean resumed, decoding, done;
    private int width, height;
    private TextView guidance;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        int back = MainActivity.BACK, ink = MainActivity.INK, muted = MainActivity.MUTED, accent = MainActivity.ACCENT;
        getWindow().setStatusBarColor(back); getWindow().setNavigationBarColor(Build.VERSION.SDK_INT >= 26 ? back : MainActivity.NAV_DARK);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR |
                (Build.VERSION.SDK_INT >= 26 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0));
        LinearLayout view = new LinearLayout(this); view.setOrientation(LinearLayout.VERTICAL); view.setBackgroundColor(back);
        TextView title = new TextView(this); title.setText("扫描配对二维码"); title.setTextColor(ink); title.setTextSize(22);
        title.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD); title.setPadding(dp(18), dp(14), dp(18), 0);
        view.addView(title);
        guidance = new TextView(this); guidance.setTextColor(muted); guidance.setTextSize(15); guidance.setPadding(dp(18), dp(6), dp(18), dp(14));
        guidance.setText("将镜头对准另一台设备上显示的网渡二维码。"); view.addView(guidance);
        preview = new SurfaceView(this); preview.getHolder().addCallback(this);
        view.addView(preview, new LinearLayout.LayoutParams(-1, 0, 1));
        Button close = new Button(this); close.setText("返回，使用配对码连接"); close.setTextColor(Color.WHITE);
        close.setBackgroundTintList(android.content.res.ColorStateList.valueOf(accent)); close.setMinHeight(dp(48));
        LinearLayout.LayoutParams closeLayout = new LinearLayout.LayoutParams(-1, -2); closeLayout.setMargins(dp(14), dp(8), dp(14), dp(8));
        close.setOnClickListener(v -> finish()); view.addView(close, closeLayout);
        if (Build.VERSION.SDK_INT >= 35) view.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom); return insets;
        });
        setContentView(view);
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 7);
        }
    }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    @Override public void onRequestPermissionsResult(int r, String[] p, int[] grants) {
        super.onRequestPermissionsResult(r, p, grants);
        if (r == 7 && grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) startPreview();
        else guidance.setText("未获得相机权限，请返回后粘贴配对码。");
    }
    @Override protected void onResume() { super.onResume(); resumed = true; startPreview(); }
    @Override protected void onPause() { resumed = false; stopPreview(); super.onPause(); }
    @Override protected void onDestroy() { reader.shutdownNow(); super.onDestroy(); }
    @Override public void surfaceCreated(SurfaceHolder holder) { surface = holder; startPreview(); }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { surface = holder; startPreview(); }
    @Override public void surfaceDestroyed(SurfaceHolder holder) { surface = null; stopPreview(); }
    private void startPreview() {
        if (!resumed || surface == null || camera != null || done || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            Camera.CameraInfo info = new Camera.CameraInfo(); int rear = -1;
            for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
                Camera.getCameraInfo(i, info); if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) { rear = i; break; }
            }
            if (rear < 0) { guidance.setText("未发现后置相机，请返回后粘贴配对码。"); return; }
            camera = Camera.open(rear);
            Camera.Parameters params = camera.getParameters(); Camera.Size best = params.getPreviewSize();
            int distance = Integer.MAX_VALUE;
            for (Camera.Size size : params.getSupportedPreviewSizes()) {
                int cost = Math.abs(size.width - 1280) + Math.abs(size.height - 720);
                if (cost < distance) { best = size; distance = cost; }
            }
            params.setPreviewSize(best.width, best.height); params.setPreviewFormat(ImageFormat.NV21);
            List<String> modes = params.getSupportedFocusModes();
            if (modes != null && modes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            camera.setParameters(params); width = best.width; height = best.height;
            int rotation = getWindowManager().getDefaultDisplay().getRotation() * 90;
            camera.setDisplayOrientation((info.orientation - rotation + 360) % 360);
            camera.setPreviewDisplay(surface); camera.startPreview(); nextFrame();
        } catch (IOException | RuntimeException e) {
            stopPreview(); guidance.setText("无法打开相机，请返回后粘贴配对码。");
        }
    }
    private void nextFrame() {
        if (camera == null || decoding || done || !resumed) return;
        camera.setOneShotPreviewCallback((data, source) -> {
            if (camera != source || data == null || done) return;
            decoding = true; final int w = width, h = height;
            reader.execute(() -> {
                String value = null;
                try {
                    PlanarYUVLuminanceSource luminance = new PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false);
                    value = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(luminance))).getText();
                } catch (ReaderException | RuntimeException ignored) {}
                final String found = value;
                runOnUiThread(() -> {
                    decoding = false;
                    if (camera == source && resumed && found != null) {
                        if (found.startsWith("LT1:")) { done = true; setResult(RESULT_OK, new Intent().putExtra("code", found)); finish(); return; }
                        guidance.setText("这不是网渡配对二维码，请扫描对方设备上的配对码。");
                    }
                    nextFrame();
                });
            });
        });
    }
    private void stopPreview() {
        if (camera == null) return;
        try { camera.setPreviewCallback(null); camera.stopPreview(); }
        catch (RuntimeException ignored) {} finally { camera.release(); camera = null; }
    }
}
