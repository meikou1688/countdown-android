package com.meikou.countdown;

/**
 * 鈴聲組合器：使用你提供的鈴聲樣本（assets/bell.pcm，48kHz 16-bit 單聲道，1.2 秒）。
 *  - 「一聲」＝完整的一次鈴聲，讓它自然響完。
 *  - 兩聲、三聲：前一聲敲完後隔 0.1 秒就敲下一聲（每聲起點相距 0.32 秒），
 *    前一聲的餘音不剪掉，自然延續到下一聲底下；最後一聲完整響完。
 *  - 「短響＋長響」：短聲敲完後隔 0.4 秒才開始長響，聽得出是兩段。
 *  - 「長響」＝每 0.2 秒再敲一次，形成連續鈴聲，最後一下自然響完。
 *  - 最後做響度最大化（柔和壓縮），聽起來更大聲但不破音。
 * 純 Java（不依賴 Android），可以在電腦上單獨執行測試。節奏定義與 assets/index.html 的 PAT 相同。
 */
public final class BellSynth {

    public static final int SR = 48000;
    static final double SHORT = 0.18;                 // 「短響」的長度（只敲一次）
    static final double GAP = 0.10;                   // 前一聲敲完到下一聲開始（餘音重疊，不剪掉）
    static final double GAP_TO_LONG = 0.40;           // 短聲敲完到長聲開始：拉長，避免聽起來像連續音
    static final double REPEAT = 0.20;                // 長響時每 0.2 秒再敲一次
    static final double STRIKE = 0.22;                // 樣本前段「敲擊」的長度
    static final double LOOP_GAP = 0.8;               // 持續響鈴時每輪間隔
    static final double END_PAD = 0.05;               // 檔案結尾留白
    static final double BOOST_DB = 10.0;              // 響度提升（dB），由限幅器控制峰值
    static final double CEILING = 0.97;               // 最大峰值（不破音）

    private static volatile float[] sample;           // 鈴聲樣本（-1～1）

    private BellSynth() {}

    /** 載入鈴聲樣本（16-bit PCM） */
    public static void setSample(short[] pcm) {
        if (pcm == null || pcm.length == 0) return;
        float[] f = new float[pcm.length];
        for (int i = 0; i < pcm.length; i++) f[i] = pcm[i] / 32768f;
        sample = f;
    }

    public static boolean hasSample() { return sample != null; }

    private static float[] sample() {
        float[] s = sample;
        if (s == null) { s = fallbackSample(); sample = s; }
        return s;
    }

    static double ringLen() { return sample().length / (double) SR; }

    /** 回傳 {響/停(1/0), 秒數} 序列 */
    public static double[][] pattern(String id) {
        switch (id) {
            case "s1":  return new double[][]{{1, SHORT}};
            case "s2":  return new double[][]{{1, SHORT}, {0, GAP}, {1, SHORT}};
            case "s3":  return new double[][]{{1, SHORT}, {0, GAP}, {1, SHORT}, {0, GAP}, {1, SHORT}};
            case "s1l": return new double[][]{{1, SHORT}, {0, GAP_TO_LONG}, {1, 1.5}};
            case "l3":  return new double[][]{{1, 3.0}};
            default:    return null;
        }
    }

    /** 一個「響」要敲幾下 */
    static int strikes(double dur) {
        if (dur <= 0.3) return 1;
        return Math.max(2, (int) Math.floor((dur - STRIKE) / REPEAT + 1e-9) + 1);
    }

    /**
     * 實際時間軸：{類型, 秒數}，類型 1＝敲擊、2＝最後的自然餘音、0＝到下一聲前的間隔。
     * 中間每一聲的餘音會延續到下一聲底下（不剪掉），只有最後一聲後面接完整餘音。
     */
    public static double[][] timeline(String id) {
        double[][] p = pattern(id);
        if (p == null) return null;
        double tail = ringLen() - STRIKE;
        java.util.List<double[]> out = new java.util.ArrayList<>();
        for (double[] x : p) {
            if (x[0] == 1) {
                int n = strikes(x[1]);
                out.add(new double[]{1, (n - 1) * REPEAT + STRIKE});
            } else out.add(new double[]{0, x[1]});
        }
        out.add(new double[]{2, tail});
        return out.toArray(new double[0][]);
    }

    /** 整段鈴聲的長度（秒） */
    public static double duration(String id) {
        double[][] tl = timeline(id);
        if (tl == null) return 0;
        double d = 0;
        for (double[] x : tl) d += x[1];
        return d;
    }

    /** 產生 16-bit PCM；loop=true 時尾端留間隔，可無縫重複 */
    public static short[] render(String id, boolean loop) {
        double[][] tl = timeline(id);
        if (tl == null) return null;
        float[] s = sample();
        int n = (int) Math.round((duration(id) + (loop ? LOOP_GAP : END_PAD)) * SR);
        double[] buf = new double[n];

        double t0 = 0;
        long seed = 777L;
        for (double[] x : tl) {
            if (x[0] == 1) {
                int count = (int) Math.round((x[1] - STRIKE) / REPEAT) + 1;
                for (int k = 0; k < count; k++) {
                    seed = seed * 6364136223846793005L + 1442695040888963407L;
                    double vel = 0.93 + 0.07 * ((seed >>> 11) / (double) (1L << 53));   // 每一下力道略有不同
                    int start = (int) Math.round((t0 + k * REPEAT) * SR);
                    int len = Math.min(s.length, n - start);
                    for (int i = 0; i < len; i++) buf[start + i] += vel * s[i];
                }
            }
            t0 += x[1];
        }

        // 響度最大化：先正規化，再提升 10 dB，用「預看限幅器」壓住峰值（不改變音色、不破音）
        double peak = 1e-9;
        for (double v : buf) peak = Math.max(peak, Math.abs(v));
        double g0 = Math.pow(10, BOOST_DB / 20) / peak;
        int la = (int) (0.002 * SR);                          // 預看 2 毫秒
        double rel = 1 - Math.exp(-1.0 / (0.08 * SR));       // 釋放 80 毫秒
        // 每個取樣需要的增益
        double[] need = new double[n];
        for (int i = 0; i < n; i++) {
            double a = Math.abs(buf[i]) * g0;
            need[i] = a > CEILING ? CEILING / a : 1.0;
        }
        // 往後看 la 個取樣的最小值（單調佇列）
        double[] gmin = new double[n];
        int[] dq = new int[n];
        int head = 0, tailIdx = 0;
        for (int i = n - 1; i >= 0; i--) {
            while (tailIdx > head && need[dq[tailIdx - 1]] >= need[i]) tailIdx--;
            dq[tailIdx++] = i;
            while (dq[head] > i + la) head++;
            gmin[i] = need[dq[head]];
        }
        // 平滑：下降立刻跟上（有預看），回升慢慢放開
        short[] out = new short[n];
        double g = 1.0;
        double[] sm = new double[n];
        for (int i = 0; i < n; i++) {
            g = gmin[i] < g ? gmin[i] : g + (gmin[i] - g) * rel;
            sm[i] = g;
        }
        // 再做 1 毫秒平均，避免增益跳動產生雜音（取較小值確保不超過上限）
        int w = Math.max(1, (int) (0.001 * SR));
        double acc = 0;
        for (int i = 0; i < n; i++) {
            acc += sm[i];
            if (i >= w) acc -= sm[i - w];
            double avg = acc / Math.min(i + 1, w);
            double v = buf[i] * g0 * Math.min(avg, sm[i]);
            if (v > CEILING) v = CEILING; else if (v < -CEILING) v = -CEILING;
            out[i] = (short) Math.round(v * 32767);
        }
        return out;
    }

    /* ---------- 備援：找不到樣本時，用合成的鬧鐘鈴聲 ---------- */
    private static float[] fallbackSample() {
        int n = (int) Math.round(1.2 * SR);
        double[] bells = {2093.0, 2349.3}, ratio = {1.0, 2.0, 2.92, 4.16}, amp = {1.0, 0.42, 0.30, 0.16}, decay = {0.22, 0.14, 0.09, 0.05};
        double[] buf = new double[n];
        for (int k = 0; k < 4; k++) {
            int st = (int) Math.round(k / 18.0 * SR);
            for (int i = 0; st + i < n; i++) {
                double t = (double) i / SR, v = 0;
                for (int j = 0; j < ratio.length; j++) v += amp[j] * Math.exp(-t / decay[j]) * Math.sin(2 * Math.PI * bells[k % 2] * ratio[j] * t);
                buf[st + i] += v * Math.min(1, t / 0.0015);
            }
        }
        int fade = (int) (0.3 * SR);
        double peak = 1e-9;
        for (double v : buf) peak = Math.max(peak, Math.abs(v));
        float[] f = new float[n];
        for (int i = 0; i < n; i++) {
            double v = buf[i] / peak;
            if (i > n - fade) { double r = (double) (n - i) / fade; v *= 0.5 - 0.5 * Math.cos(Math.PI * r); }
            f[i] = (float) v;
        }
        return f;
    }
}
