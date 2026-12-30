package com.meikou.countdown;

import android.app.AutomaticZenRule;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.service.notification.Condition;
import android.service.notification.ZenPolicy;

/**
 * 全螢幕執行時暫停其他 App 的通知（不跳出、不響、不震動），離開就恢復。
 * 透過系統的「勿擾」達成，使用者要先在系統設定允許本 App 存取勿擾。
 *  - Android 10 以上：使用本 App 專屬的勿擾規則（AutomaticZenRule），只開關自己的規則，
 *    不會動到使用者原本的勿擾設定。Android 15 起系統也只允許這種做法。
 *  - Android 7～9：沒有這種規則，改為先記下原本的勿擾設定，離開時還原；
 *    使用者本來就開著勿擾時完全不更動。
 * 鬧鐘、媒體聲音與來電不受影響，所以本 App 自己的鈴聲照常響。
 */
final class QuietMode {

    private static final String PREFS = "quiet_mode";

    private QuietMode() {}

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    private static NotificationManager nm(Context c) {
        return (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
    }

    static boolean isWanted(Context c) { return prefs(c).getBoolean("wanted", false); }

    static void setWanted(Context c, boolean on) { prefs(c).edit().putBoolean("wanted", on).apply(); }

    /** 使用者是否已在系統設定允許本 App 存取勿擾 */
    static boolean isGranted(Context c) {
        try { return nm(c).isNotificationPolicyAccessGranted(); } catch (Throwable e) { return false; }
    }

    /** 開啟系統的「勿擾存取權」清單；手機沒有這個畫面時回傳 false */
    static boolean openAccessSettings(Context c) {
        try {
            c.startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * 開始或結束暫停通知，重複呼叫沒有副作用。
     * 狀態存在手機裡：萬一 App 在全螢幕時被系統關掉，下次開啟 App 會先恢復。
     */
    static void apply(Context c, boolean on) {
        on = on && isWanted(c) && isGranted(c);
        if (on == prefs(c).getBoolean("engaged", false)) return;
        try {
            if (Build.VERSION.SDK_INT >= 29) applyRule(c, on);
            else applyGlobal(c, on);
            prefs(c).edit().putBoolean("engaged", on).apply();
        } catch (Throwable ignored) {
            // 不影響時鐘與計時。權限被收回時，系統會自己移除規則，這裡只要清掉記錄
            if (!isGranted(c)) prefs(c).edit().putBoolean("engaged", false).apply();
        }
    }

    /* ---------- Android 10 以上：專屬規則 ---------- */

    @android.annotation.TargetApi(29)
    private static void applyRule(Context c, boolean on) {
        NotificationManager nm = nm(c);
        Uri cond = new Uri.Builder().scheme(Condition.SCHEME).authority(c.getPackageName()).appendPath("fullscreen").build();
        String id = prefs(c).getString("rule_id", null);
        AutomaticZenRule rule = null;
        if (id != null) {
            try { rule = nm.getAutomaticZenRule(id); } catch (Throwable ignored) {}
        }
        if (rule == null) {                       // 第一次使用，或規則已被使用者刪除
            if (!on) return;
            ZenPolicy policy = new ZenPolicy.Builder()
                    .disallowAllSounds()
                    .allowAlarms(true)
                    .allowMedia(true)
                    .allowCalls(ZenPolicy.PEOPLE_TYPE_ANYONE)
                    .showPeeking(false)
                    .showFullScreenIntent(false)
                    .showLights(false)
                    .showInAmbientDisplay(false)
                    .build();
            rule = new AutomaticZenRule(c.getString(R.string.app_name) + "全螢幕", null,
                    new ComponentName(c, MainActivity.class), cond, policy,
                    NotificationManager.INTERRUPTION_FILTER_PRIORITY, true);
            id = nm.addAutomaticZenRule(rule);
            prefs(c).edit().putString("rule_id", id).apply();
        }
        nm.setAutomaticZenRuleState(id, new Condition(cond, "全螢幕執行時",
                on ? Condition.STATE_TRUE : Condition.STATE_FALSE));
    }

    /* ---------- Android 7～9：記下原設定，離開時還原 ---------- */

    @SuppressWarnings("deprecation")
    private static void applyGlobal(Context c, boolean on) {
        NotificationManager nm = nm(c);
        SharedPreferences p = prefs(c);
        if (on) {
            p.edit().remove("changed").apply();
            if (nm.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_ALL) return;
            NotificationManager.Policy old = nm.getNotificationPolicy();
            // 用 commit：先確實存好原設定，再去更改
            p.edit().putBoolean("changed", true)
                    .putInt("old_cat", old.priorityCategories)
                    .putInt("old_call", old.priorityCallSenders)
                    .putInt("old_msg", old.priorityMessageSenders)
                    .putInt("old_fx", old.suppressedVisualEffects)
                    .commit();
            int cat = NotificationManager.Policy.PRIORITY_CATEGORY_CALLS;
            int fx = NotificationManager.Policy.SUPPRESSED_EFFECT_SCREEN_ON
                    | NotificationManager.Policy.SUPPRESSED_EFFECT_SCREEN_OFF;
            if (Build.VERSION.SDK_INT >= 28) {
                cat |= NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS
                        | NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA;
                fx |= NotificationManager.Policy.SUPPRESSED_EFFECT_PEEK
                        | NotificationManager.Policy.SUPPRESSED_EFFECT_FULL_SCREEN_INTENT
                        | NotificationManager.Policy.SUPPRESSED_EFFECT_LIGHTS
                        | NotificationManager.Policy.SUPPRESSED_EFFECT_AMBIENT;
            }
            nm.setNotificationPolicy(new NotificationManager.Policy(cat,
                    NotificationManager.Policy.PRIORITY_SENDERS_ANY,
                    NotificationManager.Policy.PRIORITY_SENDERS_ANY, fx));
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY);
        } else if (p.getBoolean("changed", false)) {
            // 期間使用者自己換成別種勿擾模式時，只還原細項，不關掉他選的模式
            if (nm.getCurrentInterruptionFilter() == NotificationManager.INTERRUPTION_FILTER_PRIORITY) {
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL);
            }
            nm.setNotificationPolicy(new NotificationManager.Policy(p.getInt("old_cat", 0),
                    p.getInt("old_call", 0), p.getInt("old_msg", 0), p.getInt("old_fx", 0)));
            p.edit().remove("changed").apply();
        }
    }
}
