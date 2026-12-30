package com.meikou.countdown;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;
import android.graphics.Color;
import android.graphics.Insets;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.view.DisplayCutout;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

/**
 * 全螢幕倒數計時。
 * 原生外殼：全螢幕、螢幕常亮、返回鍵、瀏海安全距離、WebView 當機自動復原、
 * 倒數中可顯示在鎖定畫面上；計時與響鈴交給 TimerService（螢幕關閉也照常運作）。
 * 畫面與計時邏輯：assets/index.html。
 */
public class MainActivity extends Activity {

    private static final String START_URL = "file:///android_asset/index.html";

    private FrameLayout root;
    private WebView web;
    private Bridge bridge;
    private int[] insetsCss = {0, 0, 0, 0};
    private boolean started;       // App 正顯示在螢幕上
    private boolean pageFull;      // 頁面正在全螢幕執行（不是設定畫面）
    private Object backCallback;   // OnBackInvokedCallback（Android 13+）；用 Object 避免舊版系統載入失敗

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);      // 螢幕常亮
        w.getDecorView().setBackgroundColor(Color.BLACK);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(lp);
        }
        setVolumeControlStream(AudioManager.STREAM_ALARM);                // 音量鍵＝鬧鐘音量

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        setContentView(root);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            readCutout(insets);
            pushInsets();
            return insets;
        });

        createWebView();
        hideSystemBars();

        if (Build.VERSION.SDK_INT >= 33) registerBack();
        if (TimerService.isActive(this)) setShowOnLock(true);   // 倒數中重新開啟 App
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (TimerService.isActive(this)) setShowOnLock(true);
        syncPage();
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        updateQuiet();
    }

    @Override
    protected void onStop() {
        started = false;
        updateQuiet();             // 切到別的 App、關螢幕：馬上恢復通知
        super.onStop();
    }

    @Override
    public void onMultiWindowModeChanged(boolean inMultiWindow) {
        super.onMultiWindowModeChanged(inMultiWindow);
        updateQuiet();
    }

    /* ---------- 全螢幕執行時暫停通知 ---------- */
    /** 頁面進入／離開全螢幕執行時呼叫 */
    void setPageFull(boolean full) {
        pageFull = full;
        updateQuiet();
    }

    /** 設定畫面的開關；還沒允許勿擾存取時，帶使用者到系統設定 */
    void setQuietWanted(boolean on) {
        QuietMode.setWanted(this, on);
        if (on && !QuietMode.isGranted(this) && !QuietMode.openAccessSettings(this)) {
            QuietMode.setWanted(this, false);
            Toast.makeText(this, "這支手機沒有提供勿擾存取設定", Toast.LENGTH_LONG).show();
        }
        updateQuiet();
        syncPage();
    }

    private void updateQuiet() {
        QuietMode.apply(this, started && pageFull && !isInMultiWindowMode());
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncPage();
    }

    /** 回到 App（或螢幕重新打開）時，讓網頁依原生計時器的狀態更新畫面 */
    private void syncPage() {
        if (web != null) web.evaluateJavascript("window.__sync&&window.__sync()", null);
    }

    /** 倒數中／響鈴中：可顯示在鎖定畫面上並點亮螢幕，不用解鎖就能看到時間、停止鈴聲 */
    @SuppressWarnings("deprecation")
    void setShowOnLock(boolean on) {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(on);
            setTurnScreenOn(on);
        } else {
            int f = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON;
            if (on) getWindow().addFlags(f); else getWindow().clearFlags(f);
        }
    }

    /* ---------- 第一次開始倒數時：通知權限、電池最佳化例外 ---------- */
    void askPermissionsOnce() {
        SharedPreferences p = getSharedPreferences("app", MODE_PRIVATE);
        if (p.getBoolean("perm_asked", false)) return;
        p.edit().putBoolean("perm_asked", true).apply();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        } else {
            askBatteryOnce();
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == 1) askBatteryOnce();
    }

    /** 請系統不要因為省電而暫停倒數（螢幕關閉很久時也能準時響鈴） */
    @SuppressLint("BatteryLife")
    private void askBatteryOnce() {
        SharedPreferences p = getSharedPreferences("app", MODE_PRIVATE);
        if (p.getBoolean("battery_asked", false)) return;
        p.edit().putBoolean("battery_asked", true).apply();
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            }
        } catch (Throwable ignored) {}
    }

    @android.annotation.TargetApi(33)
    private void registerBack() {
        OnBackInvokedCallback cb = this::handleBack;
        backCallback = cb;
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb);
    }

    @android.annotation.TargetApi(33)
    private void unregisterBack() {
        if (backCallback instanceof OnBackInvokedCallback) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback((OnBackInvokedCallback) backCallback);
        }
    }

    @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
    private void createWebView() {
        setPageFull(false);                              // 頁面載入後會自己回報
        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);                    // 記住上次的設定
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setTextZoom(100);                              // 不受系統字體大小影響，版面不跑掉
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setSupportZoom(false);
        s.setUserAgentString(s.getUserAgentString() + " CountdownApp/1.1");

        if (bridge == null) bridge = new Bridge(this, root);
        web.addJavascriptInterface(bridge, "AndroidBell");

        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                // 只允許 App 內建頁面，避免任何外部網址取得 AndroidBell 介面
                return !req.getUrl().toString().startsWith("file:///android_asset/");
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                pushInsets();
            }

            @android.annotation.TargetApi(26)
            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // WebView 繪圖程序被系統回收或當機時，重建畫面而不是讓 App 閃退；
                // 倒數與響鈴由 TimerService 繼續負責，新畫面載入後會自動還原
                root.removeView(view);
                view.destroy();
                createWebView();
                return true;
            }
        });

        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        web.loadUrl(START_URL);
    }

    /* ---------- 瀏海／挖孔安全距離 → CSS ---------- */
    private void readCutout(WindowInsets insets) {
        float d = getResources().getDisplayMetrics().density;
        int t = 0, r = 0, b = 0, l = 0;
        if (Build.VERSION.SDK_INT >= 30) {
            Insets i = insets.getInsets(WindowInsets.Type.displayCutout());
            t = i.top; r = i.right; b = i.bottom; l = i.left;
        } else if (Build.VERSION.SDK_INT >= 28) {
            DisplayCutout c = insets.getDisplayCutout();
            if (c != null) { t = c.getSafeInsetTop(); r = c.getSafeInsetRight(); b = c.getSafeInsetBottom(); l = c.getSafeInsetLeft(); }
        }
        insetsCss = new int[]{Math.round(t / d), Math.round(r / d), Math.round(b / d), Math.round(l / d)};
    }

    private void pushInsets() {
        if (web == null) return;
        int[] i = insetsCss;
        web.evaluateJavascript("window.__setInsets&&window.__setInsets(" + i[0] + "," + i[1] + "," + i[2] + "," + i[3] + ")", null);
    }

    /* ---------- 全螢幕 ---------- */
    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            w.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    /* ---------- 返回鍵 ---------- */
    /** 交給頁面判斷：倒數中→暫停、響鈴中→停止、暫停→回設定；頁面不處理時才離開 App */
    private void handleBack() {
        if (web == null) { finish(); return; }
        web.evaluateJavascript("window.__onBack ? window.__onBack() : false", value -> {
            if (!"true".equals(value)) finish();
        });
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {          // Android 12 以下
        handleBack();
    }

    @Override
    protected void onDestroy() {
        if (Build.VERSION.SDK_INT >= 33) unregisterBack();
        // 不停止 TimerService：畫面關掉後倒數與響鈴仍會繼續
        if (web != null) {
            root.removeView(web);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
