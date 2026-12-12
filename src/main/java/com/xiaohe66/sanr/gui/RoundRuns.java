package com.xiaohe66.sanr.gui;

import java.util.ArrayList;

/**
 * 圆角矩形的「段表」：按行算出每行的内缩量，把内缩量相同的连续行合并成一段
 * {@code (y0, y1, inset)}，绘制时每段一次 fill。
 *
 * <p>半径 18 的圆弧只有约 18 档内缩，合并后一帧的绘制调用少一个量级。
 *
 * <p>★ 这块是纯几何、不依赖 Minecraft，单独拿出来是因为它的索引出过两次事：
 * 一次是子方法里 {@code Arrays.copyOf} 扩容传不回调用方，一次是缓存命中/未命中
 * 两条分支返回的数组一个带 4 个 header、一个不带，读方从第 4 项开始取就必然越界。
 * 现在只有一条返回路径，且有离线用例覆盖（见 build/selfcheck）。
 */
final class RoundRuns {

    private RoundRuns() {
    }

    /** 缓存条目 = [w, h, rad, s, (y0,y1,inset) × N]，形状只跟这四个数有关 */
    private static final ArrayList<int[]> CACHE = new ArrayList<>();

    /**
     * 取段表，带缓存。返回的数组前 4 项是 header（w/h/rad/s），段数据从下标 4 开始，
     * 每 3 个一组；缓存命中与新建走的是同一种格式。
     */
    static int[] get(int w, int h, int rad, int s) {
        for (int i = 0; i < CACHE.size(); i++) {
            int[] e = CACHE.get(i);
            if (e[0] == w && e[1] == h && e[2] == rad && e[3] == s) return e;
        }
        int[] runs = build(w, h, rad);
        int[] entry = new int[runs.length + 4];
        entry[0] = w;
        entry[1] = h;
        entry[2] = rad;
        entry[3] = s;
        System.arraycopy(runs, 0, entry, 4, runs.length);
        if (CACHE.size() > 64) CACHE.clear();
        CACHE.add(entry);
        return entry;
    }

    /**
     * 生成段表（不含 header）。
     *
     * <p>一行最多产生一段，数组按行数一次分配够，**不做中途扩容**。
     */
    static int[] build(int w, int h, int rad) {
        int[] out = new int[3 * (h + 2)];
        int n = 0;
        int top = Math.min(rad, h - rad);
        int bottomStart = Math.max(top, h - rad);

        n = band(out, n, w, rad, 0, top, false, h);
        if (bottomStart > top) {
            out[n++] = top;
            out[n++] = bottomStart;
            out[n++] = 0;
        }
        n = band(out, n, w, rad, bottomStart, h, true, h);

        int[] t = new int[n];
        System.arraycopy(out, 0, t, 0, n);
        // 相邻两段交界处各向下取整会留一条 1px 缝（开关/滑块上那条「多出来的线」）：
        // 除最后一段外，每段末行多覆盖 1 行。后面的段内缩量不会更小，会正常盖住。
        for (int i = 0; i + 3 < t.length; i += 3) {
            t[i + 1] = t[i + 1] + 1;
        }
        return t;
    }

    /** 圆弧的一段（上半圆或下半圆）：连续同内缩量的行合并 */
    private static int band(int[] out, int n, int w, int rad, int from, int to,
                            boolean bottom, int h) {
        int startY = -1;
        int inset = -1;
        for (int i = from; i < to; i++) {
            double t = bottom ? (rad - (h - i - 0.5)) : (rad - (i + 0.5));
            double v = rad - Math.sqrt(Math.max(0.0, (double) rad * rad - t * t));
            int full = (int) Math.ceil(Math.max(0.0, Math.min(v, w * 0.5)));

            if (startY < 0) {
                startY = i;
                inset = full;
            }
            else if (full != inset) {
                out[n++] = startY;
                out[n++] = i;
                out[n++] = inset;
                startY = i;
                inset = full;
            }
        }
        if (startY >= 0) {
            out[n++] = startY;
            out[n++] = to;
            out[n++] = inset;
        }
        return n;
    }
}
