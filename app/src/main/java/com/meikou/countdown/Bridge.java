package com.meikou.countdown;

import android.os.SystemClock;
import android.content.Intent;
import android.net.Uri;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.webkit.JavascriptInterface;

/**
 * 網頁畫面（assets/index.html）呼叫原生功能的介面：window.AndroidBell
 *  - play / loop / stop：試聽鈴聲
 *  - schedule / cancel / stopRing / state：把倒數時間表交給 TimerService（螢幕關閉也照常響鈴）
 *  - elapsed：包含休眠時間的時鐘，螢幕關閉再打開後倒數數字仍然正確
 */
public class Bridge {

    private final MainActivity act;
    private final View hapticView;

    Bridge(MainActivity act, View hapticView) {
        this.act = act;
        this.hapticView = hapticView;
    }

    /* ---------- 試聽 ---------- */
    @JavascriptInterface public void play(String id) { BellPlayer.get(act).preview(id); }
    @JavascriptInterface public void loop(String id) { BellPlayer.get(act).loop(id); }
    @JavascriptInterface public void stop() { BellPlayer.get(act).stop(); }

    /** 滾輪每跳一格的觸感回饋 */
    @JavascriptInterface public void tick() {
        hapticView.post(() -> {
            try { hapticView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); } catch (Throwable ignored) {}
        });
    }

    /* ---------- 倒數時間表 ---------- */
    @JavascriptInterface public double elapsed() { return SystemClock.elapsedRealtime(); }

    @JavascriptInterface public boolean schedule(String json) {
        try {
            TimerService.schedule(act, json);
            act.runOnUiThread(() -> { act.setShowOnLock(true); act.askPermissionsOnce(); });
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    @JavascriptInterface public void cancel() {
        TimerService.cancel(act);
        act.runOnUiThread(() -> act.setShowOnLock(false));
    }

    @JavascriptInterface public void stopRing() {
        TimerService.stopRing(act);
        act.runOnUiThread(() -> act.setShowOnLock(false));
    }

    @JavascriptInterface public String state() { return TimerService.stateJson(act); }

    /* ---------- 全螢幕執行時暫停通知 ---------- */
    /** 頁面進入（true）／離開（false）全螢幕執行 */
    @JavascriptInterface public void fullscreen(boolean on) { act.runOnUiThread(() -> act.setPageFull(on)); }
    @JavascriptInterface public void setQuiet(boolean on) { act.runOnUiThread(() -> act.setQuietWanted(on)); }
    @JavascriptInterface public boolean quietGranted() { return QuietMode.isGranted(act); }
    /** 開關已打開，而且系統也允許勿擾存取 */
    @JavascriptInterface public boolean quietOn() { return QuietMode.isWanted(act) && QuietMode.isGranted(act); }

    /* ---------- 隱私權政策 ---------- */
    /** 用瀏覽器打開隱私權政策。網址固定寫在這裡，網頁不能指定別的網址；本 App 自己仍然沒有網路權限 */
    @JavascriptInterface public void openPrivacy() {
        act.runOnUiThread(() -> {
            try { act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://meikoulive.com/privacy/count"))); } catch (Throwable ignored) {}
        });
    }
}
