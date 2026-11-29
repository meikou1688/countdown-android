package com.meikou.countdown;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.audiofx.LoudnessEnhancer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 鈴聲播放器（整個 App 共用一個）：用 BellSynth 組合你提供的鈴聲樣本，走「鬧鐘」音訊通道，
 * 跟手機鬧鐘同一個音量，媒體音量轉小或開靜音模式時仍會響。
 * 螢幕關閉時由 TimerService 呼叫；試聽時由網頁介面呼叫。
 */
final class BellPlayer {

    static final long LOOP_LIMIT_MS = 3 * 60 * 1000;   // 持續響鈴最長 3 分鐘
    private static final int SR = BellSynth.SR;
    private static BellPlayer instance;

    /** 自動化測試用：記錄每一次播放／停止（正式使用時為 null，不影響功能） */
    interface Listener { void on(String event); }
    static volatile Listener testListener;
    private static void report(String e) { Listener l = testListener; if (l != null) l.on(e); }

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ConcurrentHashMap<String, short[]> cache = new ConcurrentHashMap<>();
    private final Object lock = new Object();
    private Vibrator vibrator;

    static synchronized BellPlayer get(Context c) {
        if (instance == null) instance = new BellPlayer(c.getApplicationContext());
        return instance;
    }

    @SuppressWarnings("deprecation")
    private BellPlayer(Context ctx) {
        this.ctx = ctx;
        try { vibrator = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE); } catch (Throwable ignored) {}
        loadSample(ctx);
        // 背景預先合成所有鈴聲，第一次響鈴不會延遲
        new Thread(() -> {
            for (String id : new String[]{"s1", "s2", "s3", "s1l", "l3"}) { pcm(id, false); pcm(id, true); }
        }, "bell-warmup").start();
    }

    /** 讀取鈴聲樣本 assets/bell.pcm（48kHz 16-bit 單聲道） */
    private static void loadSample(Context ctx) {
        if (BellSynth.hasSample()) return;
        try (InputStream in = ctx.getAssets().open("bell.pcm")) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int r;
            while ((r = in.read(b)) > 0) bo.write(b, 0, r);
            byte[] d = bo.toByteArray();
            short[] s = new short[d.length / 2];
            for (int i = 0; i < s.length; i++) s[i] = (short) ((d[2 * i] & 0xff) | (d[2 * i + 1] << 8));
            BellSynth.setSample(s);
        } catch (Throwable ignored) {}   // 讀不到時 BellSynth 會用合成鈴聲備援
    }

    private short[] pcm(String id, boolean loop) {
        if (id == null) return null;
        String key = id + (loop ? "L" : "");
        short[] cached = cache.get(key);
        if (cached != null) return cached;
        short[] out = BellSynth.render(id, loop);
        if (out != null) cache.put(key, out);
        return out;
    }

    /** 響一次（不會打斷正在響的鈴聲，讓每一聲都完整響完） */
    void play(String id) { report("play:" + id); start(id, false, false); }

    /** 持續響（最長 3 分鐘） */
    void loop(String id) { report("loop:" + id); start(id, true, false); }

    /** 試聽：先停掉前一個試聽再播放 */
    void preview(String id) { report("preview:" + id); start(id, false, true); }

    boolean isLooping() {
        synchronized (lock) {
            for (Playing p : tracks) if (p.loop) return true;
            return false;
        }
    }

    void stop() {
        report("stop");
        synchronized (lock) { for (Playing p : tracks) release(p); tracks.clear(); }
        try { if (vibrator != null) vibrator.cancel(); } catch (Throwable ignored) {}
    }

    private static final class Playing { AudioTrack track; LoudnessEnhancer boost; boolean loop; }
    private static final int BOOST_MB = 400;   // 額外 +4 dB 響度（系統內建的響度增強，含限幅不破音）
    private final List<Playing> tracks = new ArrayList<>();

    private void start(String id, boolean loop, boolean replace) {
        short[] d = pcm(id, loop);
        if (d == null) return;
        synchronized (lock) {
            if (replace || loop) { for (Playing p : tracks) release(p); tracks.clear(); }
            AudioTrack t = null;
            try {
                t = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ALARM)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(SR)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build())
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .setBufferSizeInBytes(d.length * 2)
                        .build();
                t.write(d, 0, d.length);
                if (loop) t.setLoopPoints(0, d.length, -1);
                LoudnessEnhancer boost = null;
                try {
                    boost = new LoudnessEnhancer(t.getAudioSessionId());
                    boost.setTargetGain(BOOST_MB);
                    boost.setEnabled(true);
                } catch (Throwable ignored) { boost = null; }   // 少數手機不支援就略過
                t.setVolume(1.0f);
                t.play();
                final Playing p = new Playing();
                p.track = t;
                p.boost = boost;
                p.loop = loop;
                tracks.add(p);
                long ms = loop ? LOOP_LIMIT_MS : (d.length * 1000L / SR + 300);
                main.postDelayed(() -> {
                    synchronized (lock) { if (tracks.remove(p)) release(p); }
                }, ms);
            } catch (Throwable e) {
                if (t != null) try { t.release(); } catch (Throwable ignored) {}
            }
        }
        vibrate(id, loop);
    }

    private static void release(Playing p) {
        try { p.track.stop(); } catch (Throwable ignored) {}
        try { p.track.release(); } catch (Throwable ignored) {}
        try { if (p.boost != null) p.boost.release(); } catch (Throwable ignored) {}
    }

    @SuppressWarnings("deprecation")
    private void vibrate(String id, boolean loop) {
        if (vibrator == null) return;
        double[][] p = BellSynth.timeline(id);        // 敲擊時震動，餘音與空白時停
        if (p == null) return;
        List<Long> ts = new ArrayList<>();
        ts.add(0L);                                   // 第一段是「停」
        for (double[] x : p) {
            long ms = Math.round(x[1] * 1000);
            if ((ts.size() % 2 == 1) == (x[0] == 1)) ts.add(ms);
            else ts.set(ts.size() - 1, ts.get(ts.size() - 1) + ms);
        }
        if (loop) ts.add(800L);
        long[] arr = new long[ts.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = ts.get(i);
        try {
            if (!vibrator.hasVibrator()) return;
            AudioAttributes aa = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build();
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator.vibrate(VibrationEffect.createWaveform(arr, loop ? 0 : -1), aa);
            } else {
                vibrator.vibrate(arr, loop ? 0 : -1, aa);           // Android 7.x
            }
        } catch (Throwable ignored) {}
    }
}
