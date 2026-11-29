package com.meikou.countdown;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * 倒數計時的「原生計時器」。
 * 螢幕關閉、App 切到背景時，網頁畫面會被系統暫停，所以響鈴時間表交給這個前景服務負責：
 *  1. 前景服務＋喚醒鎖：螢幕關閉時 CPU 繼續運作，照時間響鈴。
 *  2. 系統鬧鐘（AlarmClock）備援：手機進入深度休眠（Doze）時，也會準時喚醒。
 *  3. 時間表存在手機裡：就算系統把 App 關掉，鬧鐘喚醒後仍能接著執行。
 * 全部時間用 elapsedRealtime（開機後經過的毫秒，包含休眠），不受手動改時間影響。
 */
public class TimerService extends Service {

    static final String ACT_START = "com.meikou.countdown.START";
    static final String ACT_TICK = "com.meikou.countdown.TICK";
    static final String ACT_STOP_RING = "com.meikou.countdown.STOP_RING";

    private static final String CH_RUN = "countdown_running";
    private static final String CH_ALARM = "countdown_alarm";
    private static final int NOTIF_ID = 1001;
    private static final String PREFS = "countdown_timer";
    private static final long LATE_LIMIT_MS = 15000;     // 延遲超過 15 秒的區段鈴聲就不補響

    /** 響鈴時間表 */
    static final class Sched {
        String raw;
        long base, endAt, ringUntil;
        long[] at;
        String[] snd;
        String endSound;
        boolean endLoop, endFired, ringing;
        int next;

        /** 這一刻要做什麼（純邏輯，不碰 Android，方便測試） */
        static final class Step { String play; boolean endNow; long nextAt = -1; }

        Step step(long now) {
            Step r = new Step();
            String due = null;
            long dueAt = 0;
            while (next < at.length && at[next] <= now + 40) {
                due = snd[next];
                dueAt = at[next];
                next++;
            }
            if (!endFired && endAt <= now + 40) {
                endFired = true;
                r.endNow = true;
                return r;
            }
            if (endFired) return r;
            if (due != null && now - dueAt < LATE_LIMIT_MS) r.play = due;   // 只補響最近一個，過久的不補
            long n = endAt;
            if (next < at.length) n = Math.min(n, at[next]);
            r.nextAt = n;
            return r;
        }
    }

    private static final Object LOCK = new Object();
    private static Sched cur;
    private static TimerService running;

    private Handler h;
    private PowerManager.WakeLock wakeLock;
    private final Runnable tickRunnable = this::process;
    /** 響鈴滿 3 分鐘自動停止 */
    private final Runnable autoStop = () -> {
        BellPlayer.get(this).stop();
        synchronized (LOCK) { if (cur != null && cur.ringing) { cur = null; clear(this); } }
        shutdownIfIdle();
    };

    /* ================= 給網頁介面呼叫的靜態方法 ================= */

    /** 開始（或繼續）倒數：json = {events:[[延遲毫秒,"鈴聲"],...], end:剩餘毫秒, endSound, endLoop, snap} */
    static void schedule(Context c, String json) throws JSONException {
        Sched s = parse(json, SystemClock.elapsedRealtime());
        synchronized (LOCK) { cur = s; save(c, s); }
        Intent i = new Intent(c, TimerService.class).setAction(ACT_START);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    /** 暫停、重置、返回設定：取消所有尚未響的鈴聲 */
    static void cancel(Context c) {
        synchronized (LOCK) { cur = null; clear(c); }
        cancelAlarm(c);
        BellPlayer.get(c).stop();
        TimerService r = running;
        if (r != null) r.h.post(r::shutdownIfIdle);
    }

    /** 停止響鈴 */
    static void stopRing(Context c) { cancel(c); }

    static boolean isActive(Context c) {
        Sched s = current(c);
        return s != null && (!s.endFired || s.ringing);
    }

    static boolean isRinging(Context c) {
        Sched s = current(c);
        return s != null && s.ringing && BellPlayer.get(c).isLooping();
    }

    /** 目前狀態（JSON），網頁重新開啟時用來還原畫面 */
    static String stateJson(Context c) {
        Sched s = current(c);
        if (s == null) return "";
        try {
            JSONObject o = new JSONObject();
            o.put("active", !s.endFired || s.ringing);
            o.put("endAt", s.endAt);
            o.put("now", SystemClock.elapsedRealtime());
            o.put("ringing", s.ringing && BellPlayer.get(c).isLooping());
            o.put("endFired", s.endFired);
            JSONObject raw = new JSONObject(s.raw);
            o.put("snap", raw.optJSONObject("snap"));
            return o.toString();
        } catch (JSONException e) {
            return "";
        }
    }

    private static Sched current(Context c) {
        synchronized (LOCK) {
            if (cur == null) cur = load(c);
            return cur;
        }
    }

    /* ================= 時間表的儲存 ================= */

    private static Sched parse(String json, long base) throws JSONException {
        JSONObject o = new JSONObject(json);
        Sched s = new Sched();
        s.raw = json;
        s.base = base;
        JSONArray ev = o.optJSONArray("events");
        int n = ev == null ? 0 : ev.length();
        s.at = new long[n];
        s.snd = new String[n];
        for (int i = 0; i < n; i++) {
            JSONArray e = ev.getJSONArray(i);
            s.at[i] = base + e.getLong(0);
            s.snd[i] = e.getString(1);
        }
        s.endAt = base + o.getLong("end");
        s.endSound = o.optString("endSound", "s1l");
        s.endLoop = o.optBoolean("endLoop", true);
        if (isSilent(s.endSound)) s.endLoop = false;   // 結束選「無聲」：不響、不持續響
        return s;
    }

    private static void save(Context c, Sched s) {
        c.getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("raw", s.raw).putLong("base", s.base)
                .putInt("next", s.next).putBoolean("endFired", s.endFired)
                .putBoolean("ringing", s.ringing).putLong("ringUntil", s.ringUntil)
                .apply();
    }

    private static Sched load(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, MODE_PRIVATE);
        String raw = p.getString("raw", null);
        if (raw == null) return null;
        try {
            long base = p.getLong("base", 0);
            if (base > SystemClock.elapsedRealtime()) { clear(c); return null; }   // 手機重開機過
            Sched s = parse(raw, base);
            s.next = p.getInt("next", 0);
            s.endFired = p.getBoolean("endFired", false);
            s.ringing = p.getBoolean("ringing", false);
            s.ringUntil = p.getLong("ringUntil", 0);
            return s;
        } catch (JSONException e) {
            clear(c);
            return null;
        }
    }

    private static void clear(Context c) {
        c.getSharedPreferences(PREFS, MODE_PRIVATE).edit().clear().apply();
    }

    /* ================= 服務本體 ================= */

    @Override
    public void onCreate() {
        super.onCreate();
        h = new Handler(Looper.getMainLooper());
        running = this;
        createChannels();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACT_TICK : intent.getAction();
        Sched s = current(this);

        // 先進入前景狀態（系統規定），再決定要做什麼
        goForeground(s);

        if (ACT_STOP_RING.equals(action) || s == null) {
            if (ACT_STOP_RING.equals(action)) {
                BellPlayer.get(this).stop();
                synchronized (LOCK) { cur = null; clear(this); }
            }
            shutdownIfIdle();
            return START_NOT_STICKY;
        }
        if (ACT_START.equals(action)) h.removeCallbacksAndMessages(null);   // 新的時間表：清掉舊的排程
        acquireWake(s);
        if (s.ringing) {
            // 服務被系統重新啟動時，接續響鈴
            long left = s.ringUntil - SystemClock.elapsedRealtime();
            if (left <= 0) { autoStop.run(); return START_NOT_STICKY; }
            if (!BellPlayer.get(this).isLooping()) BellPlayer.get(this).loop(s.endSound);
            h.removeCallbacks(autoStop);
            h.postDelayed(autoStop, left);
        } else {
            process();
        }
        return START_STICKY;
    }

    /** 檢查到時間的鈴聲並播放，再安排下一次 */
    private void process() {
        Sched s;
        synchronized (LOCK) { s = cur; }
        if (s == null) return;
        long now = SystemClock.elapsedRealtime();
        Sched.Step step = s.step(now);

        if (step.endNow) {
            cancelAlarm(this);
            h.removeCallbacks(tickRunnable);
            if (s.endLoop) {
                s.ringing = true;
                s.ringUntil = now + BellPlayer.LOOP_LIMIT_MS;
                BellPlayer.get(this).loop(s.endSound);
                h.postDelayed(autoStop, BellPlayer.LOOP_LIMIT_MS);
            } else {
                if (!isSilent(s.endSound)) BellPlayer.get(this).play(s.endSound);
                final Sched done = s;
                h.postDelayed(() -> {
                    synchronized (LOCK) { if (cur == done) { cur = null; clear(this); } }
                    shutdownIfIdle();
                }, 6000);
            }
            synchronized (LOCK) { save(this, s); }
            notifyNow(alarmNotification(s));
            return;
        }
        if (step.nextAt < 0) return;

        if (step.play != null && !isSilent(step.play)) BellPlayer.get(this).play(step.play);
        synchronized (LOCK) { save(this, s); }

        h.removeCallbacks(tickRunnable);
        h.postDelayed(tickRunnable, Math.max(0, step.nextAt - now));
        setAlarm(step.nextAt);
    }

    /** 沒有進行中的時間表時才關閉服務（避免剛按下「繼續」的新時間表被關掉） */
    private void shutdownIfIdle() {
        synchronized (LOCK) { if (cur != null) return; }
        h.removeCallbacksAndMessages(null);
        cancelAlarm(this);
        releaseWake();
        try {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
            else stopForeground(true);
        } catch (Throwable ignored) {}
        stopSelf();
    }

    @Override
    public void onDestroy() {
        if (running == this) running = null;
        if (h != null) h.removeCallbacksAndMessages(null);
        releaseWake();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    /* ================= 喚醒鎖與系統鬧鐘 ================= */

    private void acquireWake(Sched s) {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Countdown:timer");
                wakeLock.setReferenceCounted(false);
            }
            long ms = Math.max(60000, s.endAt - SystemClock.elapsedRealtime() + BellPlayer.LOOP_LIMIT_MS + 60000);
            wakeLock.acquire(ms);
        } catch (Throwable ignored) {}
    }

    private void releaseWake() {
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Throwable ignored) {}
    }

    private static PendingIntent tickIntent(Context c) {
        Intent i = new Intent(c, TimerService.class).setAction(ACT_TICK);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return Build.VERSION.SDK_INT >= 26
                ? PendingIntent.getForegroundService(c, 1, i, fl)
                : PendingIntent.getService(c, 1, i, fl);
    }

    private void setAlarm(long elapsedAt) {
        try {
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            PendingIntent pi = tickIntent(this);
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, elapsedAt, pi);
                return;
            }
            long wall = System.currentTimeMillis() + (elapsedAt - SystemClock.elapsedRealtime());
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(wall, openAppIntent()), pi);
        } catch (Throwable e) {
            try {
                AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, elapsedAt, tickIntent(this));
            } catch (Throwable ignored) {}
        }
    }

    private static void cancelAlarm(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(ALARM_SERVICE);
            am.cancel(tickIntent(c));
        } catch (Throwable ignored) {}
    }

    /* ================= 通知 ================= */

    private void createChannels() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel run = new NotificationChannel(CH_RUN, "倒數中", NotificationManager.IMPORTANCE_LOW);
        run.setDescription("倒數計時進行中顯示剩餘時間");
        run.setShowBadge(false);
        run.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        NotificationChannel alarm = new NotificationChannel(CH_ALARM, "時間到", NotificationManager.IMPORTANCE_HIGH);
        alarm.setDescription("倒數結束時顯示，可直接停止響鈴");
        alarm.setSound(null, null);            // 鈴聲由 App 自己播放
        alarm.enableVibration(false);
        alarm.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(run);
        nm.createNotificationChannel(alarm);
    }

    private PendingIntent openAppIntent() {
        Intent i = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 2, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    @SuppressWarnings("deprecation")
    private Notification.Builder builder(String channel) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, channel)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_stat_timer)
                .setContentIntent(openAppIntent())
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true);
        return b;
    }

    @SuppressWarnings("deprecation")
    private Notification runningNotification(Sched s) {
        Notification.Builder b = builder(CH_RUN)
                .setContentTitle("倒數計時中")
                .setContentText("螢幕關閉也會照常倒數與響鈴")
                .setOngoing(true)
                .setCategory(Notification.CATEGORY_ALARM)
                .setPriority(Notification.PRIORITY_LOW);
        if (s != null) {
            b.setShowWhen(true)
                    .setWhen(System.currentTimeMillis() + (s.endAt - SystemClock.elapsedRealtime()))
                    .setUsesChronometer(true);
            if (Build.VERSION.SDK_INT >= 24) b.setChronometerCountDown(true);
        }
        return b.build();
    }

    static boolean isSilent(String id) { return id == null || id.isEmpty() || "none".equals(id); }

    @SuppressWarnings("deprecation")
    private Notification alarmNotification(Sched s) {
        Intent stop = new Intent(this, TimerService.class).setAction(ACT_STOP_RING);
        PendingIntent stopPi = PendingIntent.getService(this, 3, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = builder(CH_ALARM)
                .setContentTitle("時間到")
                .setContentText(s.endLoop ? "點「停止響鈴」或回到 App 停止" : "倒數結束")
                .setCategory(Notification.CATEGORY_ALARM)
                .setPriority(Notification.PRIORITY_MAX)
                .setOngoing(s.endLoop)
                .setFullScreenIntent(openAppIntent(), true);
        if (!isSilent(s.endSound)) b.addAction(new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_stat_timer), "停止響鈴", stopPi).build());
        return b.build();
    }

    private void goForeground(Sched s) {
        Notification n = (s != null && s.endFired) ? alarmNotification(s) : runningNotification(s);
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Throwable ignored) {}
    }

    private void notifyNow(Notification n) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(NOTIF_ID, n);
        } catch (Throwable ignored) {}
    }
}
