package com.htmloverlay.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.IBinder;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JsResult;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

public class OverlayService extends Service {
    private WindowManager wm;
    private WindowManager.LayoutParams lp;
    private LinearLayout root;
    private WebView web;
    private TextView grip, keyboard;
    private boolean minimized;
    private int fullWidth, fullHeight;
    private float alpha = 1f;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startNotification();
        if (intent != null && "STOP".equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (root == null) createWindow();
        loadPage();
        return START_NOT_STICKY;
    }

    private void startNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("overlay", "Overlay", NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 0,
                new Intent(this, OverlayService.class).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "overlay")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("HTML Overlay aktif")
                .setContentText("Ketuk untuk menutup")
                .setContentIntent(stop)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, n);
        }
    }

    private void createWindow() {
        wm = getSystemService(WindowManager.class);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        fullWidth = (int) (dm.widthPixels * 0.85f);
        fullHeight = (int) (dm.heightPixels * 0.5f);

        lp = new WindowManager.LayoutParams(fullWidth, fullHeight,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = (dm.widthPixels - fullWidth) / 2;
        lp.y = dp(80);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(30, 30, 30));

        LinearLayout bar = new LinearLayout(this);
        TextView drag = label("≡ Geser");
        drag.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(drag, new LinearLayout.LayoutParams(0, dp(40), 1));
        keyboard = button(bar, "⌨", v -> toggleKeyboard());
        button(bar, "↻", v -> loadPage());
        button(bar, "◐", v -> {
            alpha = alpha <= 0.45f ? 1f : alpha - 0.2f;
            lp.alpha = alpha;
            update();
        });
        button(bar, "—", v -> toggleMinimize());
        button(bar, "✕", v -> stopSelf());
        root.addView(bar);

        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient() {
            // Dialog JavaScript tidak bisa tampil dari service, jadi pakai toast.
            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                Toast.makeText(OverlayService.this, message, Toast.LENGTH_LONG).show();
                result.confirm();
                return true;
            }
        });
        root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));

        grip = label("◢");
        grip.setGravity(Gravity.END);
        root.addView(grip, new LinearLayout.LayoutParams(-1, dp(24)));

        drag.setOnTouchListener(new Drag(false));
        grip.setOnTouchListener(new Drag(true));
        wm.addView(root, lp);
    }

    private class Drag implements View.OnTouchListener {
        private final boolean resize;
        private float downX, downY;
        private int startA, startB;

        Drag(boolean resize) { this.resize = resize; }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                downX = e.getRawX();
                downY = e.getRawY();
                startA = resize ? lp.width : lp.x;
                startB = resize ? lp.height : lp.y;
            } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                int a = startA + (int) (e.getRawX() - downX);
                int b = startB + (int) (e.getRawY() - downY);
                if (resize) {
                    lp.width = fullWidth = Math.max(dp(240), a);
                    lp.height = fullHeight = Math.max(dp(160), b);
                } else {
                    lp.x = a;
                    lp.y = b;
                }
                update();
            }
            return true;
        }
    }

    private void toggleMinimize() {
        minimized = !minimized;
        web.setVisibility(minimized ? View.GONE : View.VISIBLE);
        grip.setVisibility(minimized ? View.GONE : View.VISIBLE);
        lp.height = minimized ? WindowManager.LayoutParams.WRAP_CONTENT : fullHeight;
        update();
    }

    // Jendela fokus = keyboard bisa muncul, tapi aplikasi di belakang kehilangan fokus keyboard.
    private void toggleKeyboard() {
        lp.flags ^= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        boolean on = (lp.flags & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0;
        if (on) lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        keyboard.setTextColor(on ? Color.GREEN : Color.WHITE);
        update();
    }

    private void loadPage() {
        try (InputStream in = new FileInputStream(new File(getFilesDir(), "page.html"))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            web.loadDataWithBaseURL("https://overlay.invalid/",
                    new String(out.toByteArray(), StandardCharsets.UTF_8), "text/html", "UTF-8", null);
        } catch (Exception e) {
            Toast.makeText(this, "Gagal memuat halaman", Toast.LENGTH_SHORT).show();
        }
    }

    private TextView label(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(16);
        t.setPadding(dp(8), 0, dp(8), 0);
        return t;
    }

    private TextView button(LinearLayout bar, String text, View.OnClickListener click) {
        TextView t = label(text);
        t.setGravity(Gravity.CENTER);
        t.setOnClickListener(click);
        bar.addView(t, new LinearLayout.LayoutParams(dp(40), dp(40)));
        return t;
    }

    private void update() { wm.updateViewLayout(root, lp); }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @Override
    public void onDestroy() {
        if (root != null) {
            wm.removeView(root);
            web.destroy();
            root = null;
        }
        super.onDestroy();
    }
}
