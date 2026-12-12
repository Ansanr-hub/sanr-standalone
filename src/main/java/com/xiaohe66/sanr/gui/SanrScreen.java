package com.xiaohe66.sanr.gui;

import com.xiaohe66.sanr.Module;
import com.xiaohe66.sanr.Sanr;
import com.xiaohe66.sanr.Setting;
import com.xiaohe66.sanr.mods.GuiConfig;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * 独立版 GUI。
 *
 * <p>★ 圆角：整圆公式 + **边缘像素抗锯齿**。逐行按 sqrt 算内缩量，落在边界那一格
 * 用 alpha = 覆盖比例补一笔（GUI 缩放 4 时原来 1px 一级台阶，现在看不出楼梯）。
 *
 * <p>★ 裁剪：所有绘制都过 {@link #fillC} / {@link #textC}，先夹到当前裁剪矩形里。
 * 早先是「画完再用面板色盖住头/脚」，那个矩形是方的 —— 会把面板右上/右下圆角盖成
 * 直角，也挡不住溢到面板外面的内容。现在改成真裁剪，面板四角完整，内容永远出不去。
 */
public class SanrScreen extends Screen {

    private static final int DEF_W = 362;
    private static final int DEF_H = 224;
    private static final int RAIL_W = 118;
    private static final int PAD = 14;
    private static final int HEADER = 46;
    private static final int FOOTER = 26;
    private static final int RAIL_TOP = 18;
    private static final int ROW_H = 28;
    private static final int ROW_GAP = 2;
    private static final int R_PANEL = 18;
    private static final int R_CARD = 10;

    /** 行高（卡片高 + 间隙） */
    private static final int H_KEY_ROW = 34;
    private static final int H_BOOL_ROW = 34;
    private static final int H_NUM_ROW = 40;
    private static final int H_KEY_CARD = 30;
    private static final int H_BOOL_CARD = 30;
    private static final int H_NUM_CARD = 36;
    private static final int H_RESET = 26;

    private static final int C_TEXT = 0xFF272C33;
    private static final int C_MUTED = 0xFF7C8792;
    private static final int C_ACCENT = 0xFF5AC8B0;
    private static final int C_OFF = 0xFFDDE3EA;
    private static final int C_PANEL = 0xFFF2F3F5;
    private static final int C_CARD = 0xFFE9EBEE;
    private static final int C_SEL = 0xFFFFFFFF;

    /** 选中项跨界面实例保留（反复开关界面不会跳回第一个） */
    private static int sSelected = 0;

    private int selected;
    private Setting.Num dragging = null;
    private float scrollY = 0f;

    /** 滚动条拖动状态 */
    private boolean scrollDrag = false;
    private int scrollGrabDY = 0;

    /** 当前帧鼠标位置（绘制时判断悬停用） */
    private int mouseX, mouseY;

    private final Map<Setting.Bool, Float> anim = new IdentityHashMap<>();
    /** 每行卡片 / 关键行的悬停渐变动画 */
    private final Map<Object, Float> hoverAnim = new IdentityHashMap<>();
    private float masterAnim = 0f;
    private float pageAnim = 1f;
    private Module masterModule = null;

    private static final Object KEY_KEYBIND = new Object();

    private boolean binding = false;
    private Module bindingModule = null;

    /** 当前帧的绘制器 + 裁剪矩形（左闭右开，y 同理） */
    private GuiGraphicsExtractor g;
    private int clipX0, clipY0, clipX1, clipY1;

    /** 当前帧的 GUI 缩放（1 个 GUI 像素 = 几个屏幕像素） */
    private int scale = 1;
    /** 子像素网格上使用的裁剪矩形（= clip * scale） */
    private int sx0, sy0, sx1, sy1;

    private static final Map<Integer, String> KEY_NAMES = new HashMap<>();

    /** 文本缓存：同一串文字每帧只做一次 字形序列化 / 量宽 */
    private final Map<String, FormattedCharSequence> fcsCache = new HashMap<>();
    private final Map<String, Integer> widthCache = new HashMap<>();

    public SanrScreen() {
        super(Component.literal("Sanr"));
        this.selected = Sanr.MODULES.isEmpty()
            ? 0 : Math.max(0, Math.min(sSelected, Sanr.MODULES.size() - 1));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private Integer blurSaved = null;

    /** 进场把「菜单背景模糊」调到设置值（只改数值，模糊由 BlurOnceMixin 执行一次） */
    @Override
    public void added() {
        super.added();
        try {
            var opt = this.minecraft.options.menuBackgroundBlurriness();
            this.blurSaved = opt.get();
            GuiConfig gc = gui();
            double k = gc == null ? 1.6 : gc.blur.value;
            opt.set((int) Math.max(0, Math.min(10, Math.round(k * 4))));
        }
        catch (Throwable ignored) {
        }
    }

    @Override
    public void removed() {
        try {
            if (this.blurSaved != null) {
                this.minecraft.options.menuBackgroundBlurriness().set(this.blurSaved);
                this.blurSaved = null;
            }
        }
        catch (Throwable ignored) {
        }
        sSelected = this.selected;
        super.removed();
    }

    // ---------------- 尺寸 ----------------

    private GuiConfig gui() {
        for (Module m : Sanr.MODULES) {
            if (m instanceof GuiConfig g) return g;
        }
        return null;
    }

    private int winW() {
        GuiConfig g = gui();
        int set = g == null ? DEF_W : (int) Math.round(g.width.value);
        return Math.max(280, Math.min(this.width - 20, set));
    }

    private int winH() {
        GuiConfig g = gui();
        int set = g == null ? DEF_H : (int) Math.round(g.height.value);
        return Math.max(170, Math.min(this.height - 20, set));
    }

    private int x0() {
        return (this.width - winW()) / 2;
    }

    private int y0() {
        return (this.height - winH()) / 2;
    }

    private int contentX() {
        return x0() + RAIL_W + PAD;
    }

    private int contentW() {
        return Math.max(40, winW() - RAIL_W - PAD * 2);
    }

    private int areaTop() {
        return y0() + HEADER;
    }

    private int areaBottom() {
        return y0() + winH() - FOOTER;
    }

    private int rowY(int i) {
        return y0() + RAIL_TOP + i * (ROW_H + ROW_GAP);
    }

    private Module module() {
        if (Sanr.MODULES.isEmpty()) return null;
        return Sanr.MODULES.get(Math.max(0, Math.min(this.selected, Sanr.MODULES.size() - 1)));
    }

    /** GUI 缩放（1~4）。子像素网格用它决定精度。 */
    private int guiScale() {
        try {
            return Math.max(1, Math.min(4, this.minecraft.getWindow().getGuiScale()));
        }
        catch (Throwable t) {
            return 1;
        }
    }

    // ---------------- 裁剪基元 ----------------

    private void noClip() {
        this.clipX0 = -100000;
        this.clipY0 = -100000;
        this.clipX1 = 100000;
        this.clipY1 = 100000;
    }

    private void clip(int x0, int y0, int x1, int y1) {
        this.clipX0 = x0;
        this.clipY0 = y0;
        this.clipX1 = x1;
        this.clipY1 = y1;
    }

    /** 裁剪版矩形填充（左闭右开） */
    private void fillC(int x0, int y0, int x1, int y1, int color) {
        if (x0 < this.clipX0) x0 = this.clipX0;
        if (y0 < this.clipY0) y0 = this.clipY0;
        if (x1 > this.clipX1) x1 = this.clipX1;
        if (y1 > this.clipY1) y1 = this.clipY1;
        if (x1 <= x0 || y1 <= y0) return;
        this.g.fill(x0, y0, x1, y1, color);
    }

    /** 裁剪版文字：竖向必须完整落在裁剪区内，否则不画（避免字被切成半截、糊到头上） */
    private void textC(String s, int x, int y, int color) {
        if (s == null || s.isEmpty()) return;
        if (y < this.clipY0 || y + 9 > this.clipY1) return;
        int w = widthOf(s);
        if (x + w <= this.clipX0 || x >= this.clipX1) return;
        this.g.text(this.font, fcs(s), x, y, color);
    }

    /** 不缓存的量宽（只在需要精确值、非每帧路径里用） */
    private int widthOf(String s) {
        Integer v = this.widthCache.get(s);
        if (v == null) {
            if (this.widthCache.size() > 512) this.widthCache.clear();
            v = this.font.width(fcs(s));
            this.widthCache.put(s, v);
        }
        return v;
    }

    private FormattedCharSequence fcs(String s) {
        FormattedCharSequence v = this.fcsCache.get(s);
        if (v == null) {
            if (this.fcsCache.size() > 512) this.fcsCache.clear();
            v = FormattedCharSequence.forward(s, Style.EMPTY);
            this.fcsCache.put(s, v);
        }
        return v;
    }

    // ---------------- 绘制 ----------------

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        Sanr.init();
        this.g = g;
        this.scale = guiScale();
        this.mouseX = mouseX;
        this.mouseY = mouseY;
        noClip();

        GuiConfig gc = gui();
        double darken = gc == null ? 0.14 : gc.darken.value;
        int a = (int) Math.round(Math.max(0, Math.min(1, darken)) * 255);
        if (a > 0) g.fill(0, 0, this.width, this.height, a << 24);

        int x = x0();
        int y = y0();
        int w = winW();
        int h = winH();

        // 投影 + 面板（四角都是真圆）
        rr(x - 2, y - 1, w + 4, h + 7, R_PANEL + 2, 0x1A000000);
        rr(x, y, w, h, R_PANEL, C_PANEL);

        // 面板内：左栏
        clip(x + 1, y + 1, x + w - 1, y + h - 1);
        drawRail(x, y, mouseX, mouseY);

        // 内容区：严格夹在头部与页脚之间，滚出多少切多少
        int cx = contentX();
        int cw = contentW();
        clip(cx - 2, areaTop(), x + w - 1, areaBottom());
        drawContent(x, y, cx, cw);

        // 头部 / 页脚
        clip(x + 1, y + 1, x + w - 1, y + h - 1);
        drawHeader(x, y, cx, cw);
        drawFooter(x, y, cx, cw);

        noClip();
    }

    private void drawHeader(int x, int y, int cx, int cw) {
        Module m = module();
        if (m == null) return;
        textC(m.name, cx, y + 15, C_TEXT);
        textC("Sanr 独立版  " + Sanr.VERSION, cx, y + 29, C_MUTED);
        // 设置页没有「开关」这个概念（它只改外观），不画总开关
        if (!(m instanceof GuiConfig)) {
            toggle(cx + cw - 42, y + 17, 42, 18, this.masterAnim);
        }
    }

    private void drawFooter(int x, int y, int cx, int cw) {
        int fy = y + winH() - 19;
        GuiConfig gc = gui();
        String key = (gc == null || gc.keybind == 0) ? "右Shift" : keyName(gc.keybind);
        // 窗口拉窄时逐级退让，别让文字溢出内容区（文字没有裁剪，超出去会糊到左栏上）
        String ft = "ESC 关闭    " + key + " 开关界面    滚轮滚动";
        if (widthOf(ft) > cw - 8) ft = "ESC 关闭    " + key + " 开关界面";
        if (widthOf(ft) > cw - 8) ft = "ESC 关闭    " + key;
        if (widthOf(ft) > cw - 8) ft = "ESC 关闭";
        int tw = widthOf(ft);
        int tx = Math.max(cx, cx + (cw - tw) / 2);
        fillC(tx - 10, fy - 6, tx + tw + 10, fy - 5, 0x0F000000);
        textC(ft, tx, fy, C_MUTED);
    }

    private void drawRail(int x, int y, int mx, int my) {
        fillC(x + RAIL_W, y + 22, x + RAIL_W + 1, y + winH() - 40, 0x12000000);

        for (int i = 0; i < Sanr.MODULES.size(); i++) {
            Module m = Sanr.MODULES.get(i);
            int ry = rowY(i);
            if (ry + ROW_H < this.clipY0 || ry > this.clipY1) continue;

            boolean sel = i == this.selected;
            boolean hover = mx >= x + 6 && mx <= x + RAIL_W - 6 && my >= ry && my <= ry + ROW_H;

            if (sel) rr(x + 8, ry, RAIL_W - 16, ROW_H, 9, C_SEL);
            else if (hover) rr(x + 8, ry, RAIL_W - 16, ROW_H, 9, 0x12000000);

            // 圆点 = 当前停在哪个模块（跟着选中走，不是开关）
            int dot = 8;
            rr(x + 17, ry + (ROW_H - dot) / 2 + 1, dot, dot, dot / 2, sel ? C_ACCENT : C_OFF);

            textC(m.name, x + 32, ry + (ROW_H - 8) / 2, sel ? C_TEXT : C_MUTED);
        }
    }

    private void drawContent(int x, int y, int cx, int cw) {
        Module m = module();
        if (m == null) return;

        if (this.masterModule != m) {
            this.masterModule = m;
            this.masterAnim = m.enabled ? 1f : 0f;
            this.pageAnim = 0f;
            this.scrollY = 0f;
        }
        this.masterAnim = approach(this.masterAnim, m.enabled ? 1f : 0f);
        this.pageAnim = approach(this.pageAnim, 1f);

        int top = areaTop();
        int bottom = areaBottom();
        int viewH = Math.max(1, bottom - top);
        int total = contentHeight(m);
        float maxScroll = Math.max(0f, total - viewH);
        this.scrollY = Math.max(0f, Math.min(this.scrollY, maxScroll));

        // 换页时整块内容从下方轻轻抬上来
        int slide = Math.round((1f - this.pageAnim) * 12f);
        int cy = top - Math.round(this.scrollY) + slide;

        // ---- 底：卡片（带悬停渐亮）----
        int py = cy;
        float hov = rowHover(cx, cw, py, H_KEY_CARD, KEY_KEYBIND, top, bottom);
        rr(cx, py, cw, H_KEY_CARD, R_CARD, C_CARD);
        hoverGlow(cx, py, cw, H_KEY_CARD, hov);
        py += H_KEY_ROW;
        for (Setting<?> st : m.settings) {
            boolean num = st instanceof Setting.Num;
            int hh = num ? H_NUM_CARD : H_BOOL_CARD;
            float hv = rowHover(cx, cw, py, hh, st, top, bottom);
            rr(cx, py, cw, hh, R_CARD, C_CARD);
            hoverGlow(cx, py, cw, hh, hv);
            py += num ? H_NUM_ROW : H_BOOL_ROW;
        }
        rr(cx, py + 2, 88, 20, 8, C_CARD);

        // ---- 面：文字与控件 ----
        int ty = cy;
        boolean isGui = m instanceof GuiConfig;
        textC(isGui ? "打开界面" : "按键绑定", cx + 14, ty + 4, C_TEXT);
        String kb = (this.binding && this.bindingModule == m)
            ? "按一个键…（ESC 清除）" : keyName(m.keybind);
        textC(kb, cx + cw - 14 - widthOf(kb), ty + 4, C_MUTED);
        textC(isGui ? "点一下再按键即可换快捷键" : "点一下再按键即可绑定", cx + 14, ty + 15, C_MUTED);
        ty += H_KEY_ROW;

        for (Setting<?> st : m.settings) {
            float hv = hoverAnim.getOrDefault(st, 0f);
            if (st instanceof Setting.Bool b) {
                float an = approach(this.anim.getOrDefault(b, b.value ? 1f : 0f), b.value ? 1f : 0f);
                this.anim.put(b, an);
                textC(st.name, cx + 14, ty + 4, C_TEXT);
                textC(trim(st.desc, cw - 110), cx + 14, ty + 15, C_MUTED);
                // 悬停时开关轻微放大
                int tw2 = 34 + Math.round(2 * hv);
                int th = 14 + Math.round(hv);
                toggle(cx + cw - 46 - Math.round(hv), ty + 8 - Math.round(hv / 2f), tw2, th, an);
                ty += H_BOOL_ROW;
            }
            else if (st instanceof Setting.Num n) {
                textC(st.name, cx + 14, ty + 4, C_TEXT);
                String val = n.display();
                textC(val, cx + cw - 16 - widthOf(val), ty + 4, C_MUTED);

                int bx = cx + 16;
                int bw = cw - 32;
                int by = ty + 21;
                rr(bx, by, bw, 4, 2, C_OFF);
                int fw = Math.max(6, Math.round(bw * n.ratio()));
                // 悬停 / 拖动时滑块头变大
                float k = Math.max(hv, this.dragging == n ? 1f : 0f);
                int kh = 10 + Math.round(3 * k);
                // 填充段右端必须收在「圆点最窄的顶行左边缘」以内，否则顶行会露出一条青线。
                // 圆点顶行左边缘约 fw-6.2(kh=13)，再留 2px 余量确保完全埋进圆点下方。
                int fillW = Math.max(4, fw - kh / 2 - 2);
                rr(bx, by, fillW, 4, 2, C_ACCENT);
                rr(bx + fw - kh / 2, by + 2 - kh / 2, kh, kh, kh / 2, 0xFFFFFFFF);
                ty += H_NUM_ROW;
            }
            else if (st instanceof Setting.Button btn) {
                textC(st.name, cx + 14, ty + 4, C_TEXT);
                textC(trim(st.desc, cw - 120), cx + 14, ty + 15, C_MUTED);
                // 右侧胶囊按钮
                int bw = Math.max(70, widthOf(btn.label) + 26);
                int bx = cx + cw - 14 - bw;
                rr(bx, ty + 5, bw, 20, 8, 0x1E5AC8B0);
                textC(btn.label, bx + (bw - widthOf(btn.label)) / 2, ty + 11, C_ACCENT);
                ty += H_BOOL_ROW;
            }
            else if (st instanceof Setting.Choice ch) {
                textC(st.name, cx + 14, ty + 4, C_TEXT);
                textC(trim(st.desc, cw - 140), cx + 14, ty + 15, C_MUTED);
                String v = ch.current();
                int vw = widthOf(v);
                textC(v, cx + cw - 22 - vw, ty + 4, C_ACCENT);
                textC("›", cx + cw - 14, ty + 4, C_MUTED);
                ty += H_BOOL_ROW;
            }
            else if (st instanceof Setting.ReadOnly ro) {
                textC(st.name, cx + 14, ty + 4, C_TEXT);
                String v = trim(ro.read(), cw - 130);
                textC(v, cx + cw - 14 - widthOf(v), ty + 4, C_MUTED);
                ty += H_BOOL_ROW;
            }
        }
        String reset = "重置设置";
        textC(reset, cx + (88 - widthOf(reset)) / 2, ty + 8, C_TEXT);

        // 滚动条（可拖动）
        if (maxScroll > 0f) {
            int barH = scrollBarH(viewH, total);
            int barY = top + (int) ((viewH - barH) * (this.scrollY / maxScroll));
            boolean hot = this.scrollDrag || isOnScrollBar(this.mouseX, this.mouseY);
            // 4px 宽画圆角会把首尾那一像素切掉，滚动条直接用方头
            rr(x + winW() - 9, barY, 4, barH, 0, hot ? 0x70000000 : 0x3C000000);
        }
    }

    /** 一行卡片的悬停进度（0~1），顺便做平滑 */
    private float rowHover(int cx, int cw, int ty, int hh, Object key, int top, int bottom) {
        boolean in = this.mouseX >= cx && this.mouseX <= cx + cw
            && this.mouseY >= Math.max(ty, top) && this.mouseY <= Math.min(ty + hh, bottom);
        float a = approach(this.hoverAnim.getOrDefault(key, 0f), in ? 1f : 0f);
        this.hoverAnim.put(key, a);
        return a;
    }

    /** 悬停时给卡片铺一层很淡的白（浅色主题下就是"亮一点"） */
    private void hoverGlow(int cx, int ty, int cw, int hh, float a) {
        if (a <= 0.02f) return;
        int alpha = (int) Math.round(a * 0x30);
        if (alpha <= 0) return;
        rr(cx, ty, cw, hh, R_CARD, alpha << 24 | 0xFFFFFF);
    }

    private int scrollBarH(int viewH, int total) {
        return Math.max(18, (int) (viewH * (viewH / (float) Math.max(1, total))));
    }

    private boolean isOnScrollBar(int mx, int my) {
        int x = x0();
        return mx >= x + winW() - 13 && mx <= x + winW() - 2
            && my >= areaTop() && my <= areaBottom();
    }

    private void scrollToBar(int my) {
        Module m = module();
        if (m == null) return;
        int top = areaTop();
        int viewH = Math.max(1, areaBottom() - top);
        int total = contentHeight(m);
        float max = Math.max(0f, total - viewH);
        if (max <= 0f) return;
        int barH = scrollBarH(viewH, total);
        int travel = Math.max(1, viewH - barH);
        float r = (my - top - this.scrollGrabDY) / (float) travel;
        this.scrollY = Math.max(0f, Math.min(1f, r)) * max;
    }

    // ---------------- 圆角（子像素网格 + 整圆公式） ----------------

    /**
     * 圆角矩形。
     *
     * <p>★ 关键：GUI 坐标只有整数，GUI 缩放 4 时一格 = 屏幕 4 像素，逐行画出来就是
     * 4px 一级的台阶 —— 只补 alpha 治不了。这里把 pose 矩阵按 {@code 1/scale}
     * 缩一下，再把坐标乘上 scale，等于在**物理像素**网格上画，弧线不再有台阶。
     *
     * <p>{@code fill} 内部会把 pose 快照进渲染状态，所以缩放真的会生效。
     */
    private void rr(int x, int y, int w, int h, int r, int color) {
        if (w <= 0 || h <= 0) return;
        // 完全在裁剪区外就别算了（滚出可视区的卡片一帧直接跳过）
        if (x + w <= this.clipX0 || x >= this.clipX1
            || y + h <= this.clipY0 || y >= this.clipY1) return;
        int rad = Math.min(r, Math.min(w, h) / 2);
        int s = this.scale;
        if (s <= 1) {
            rrGrid(x, y, w, h, rad, color, 1);
            return;
        }
        var pose = this.g.pose();
        pose.pushMatrix();
        try {
            pose.scale(1f / s, 1f / s);
            rrGrid(x * s, y * s, w * s, h * s, rad * s, color, s);
        }
        finally {
            pose.popMatrix();
        }
    }

    private void rrGrid(int x, int y, int w, int h, int rad, int color, int s) {
        this.sx0 = this.clipX0 * s;
        this.sy0 = this.clipY0 * s;
        this.sx1 = this.clipX1 * s;
        this.sy1 = this.clipY1 * s;

        if (rad <= 0) {
            fillSub(x, y, x + w, y + h, color);
            return;
        }
        if (s == 1) {
            rrRowsAA(x, y, w, h, rad, color);
            return;
        }

        int[] e = RoundRuns.get(w, h, rad, s);
        for (int i = 4; i < e.length; i += 3) {
            int ry0 = e[i];
            int ry1 = e[i + 1];
            int ins = e[i + 2];
            fillSub(x + ins, y + ry0, x + w - ins, y + ry1, color);
        }
    }

    /** 1:1 时逐行画并补边缘 alpha（GUI 缩放 1 时用） */
    private void rrRowsAA(int x, int y, int w, int h, int rad, int color) {
        for (int i = 0; i < h; i++) {
            int yy = y + i;
            if (yy < this.sy0 || yy >= this.sy1) continue;
            double t;
            if (i < rad) t = rad - (i + 0.5);
            else if (i >= h - rad) t = rad - (h - i - 0.5);
            else t = 0.0;

            double inset = t == 0.0 ? 0.0 : rad - Math.sqrt(Math.max(0.0, (double) rad * rad - t * t));
            if (inset < 0.0) inset = 0.0;
            if (inset > w * 0.5) inset = w * 0.5;

            int full = (int) Math.ceil(inset);
            double frac = full - inset;
            int lx = x + full;
            int rx = x + w - full;
            if (rx > lx) fillSub(lx, yy, rx, yy + 1, color);

            if (full > 0 && frac > 0.04) {
                int a = (color >>> 24) & 0xFF;
                int ea = (int) Math.round(a * frac);
                if (ea > 0) {
                    int ec = (ea << 24) | (color & 0xFFFFFF);
                    fillSub(x + full - 1, yy, x + full, yy + 1, ec);
                    fillSub(x + w - full, yy, x + w - full + 1, yy + 1, ec);
                }
            }
        }
    }

    /** 子像素网格上的填充（裁剪矩形已乘过 scale） */
    private void fillSub(int x0, int y0, int x1, int y1, int color) {
        if (x0 < this.sx0) x0 = this.sx0;
        if (y0 < this.sy0) y0 = this.sy0;
        if (x1 > this.sx1) x1 = this.sx1;
        if (y1 > this.sy1) y1 = this.sy1;
        if (x1 <= x0 || y1 <= y0) return;
        this.g.fill(x0, y0, x1, y1, color);
    }

    private void toggle(int x, int y, int w, int h, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int cr = (int) (0xDD + (0x5A - 0xDD) * t);
        int cg = (int) (0xE3 + (0xC8 - 0xE3) * t);
        int cb = (int) (0xEA + (0xB0 - 0xEA) * t);
        rr(x, y, w, h, h / 2, 0xFF000000 | (cr << 16) | (cg << 8) | cb);

        int knob = h - 4;
        int travel = w - knob - 4;
        int kx = x + 2 + Math.round(travel * t);
        rr(kx, y + 2, knob, knob, knob / 2, 0xFFFFFFFF);
    }

    private float approach(float cur, float target) {
        float d = target - cur;
        if (Math.abs(d) < 0.01f) return target;
        return cur + d * 0.45f;
    }

    private String trim(String s, int maxW) {
        if (s == null) return "";
        // 描述里用 \n 写多行说明（给未来的提示框用），列表里只显示第一行；
        // 不切掉的话 '\n' 会被当成缺字方块画出来，宽度也算错
        int nl = s.indexOf('\n');
        if (nl >= 0) s = s.substring(0, nl);
        if (widthOf(s) <= maxW) return s;
        String out = s;
        while (out.length() > 1 && widthOf(out + "…") > maxW) {
            out = out.substring(0, out.length() - 1);
        }
        return out + "…";
    }

    private String keyName(int code) {
        if (code == 0) return "未绑定";
        String c = KEY_NAMES.get(code);
        if (c != null) return c;
        String n = keyName0(code);
        KEY_NAMES.put(code, n);
        return n;
    }

    private String keyName0(int code) {
        try {
            String n = org.lwjgl.glfw.GLFW.glfwGetKeyName(code, 0);
            if (n != null && !n.isBlank()) return n.toUpperCase(java.util.Locale.ROOT);
        }
        catch (Throwable ignored) {
        }
        if (code >= 290 && code <= 314) return "F" + (code - 289);
        if (code == 340) return "左Shift";
        if (code == 344) return "右Shift";
        if (code == 341) return "左Ctrl";
        if (code == 345) return "右Ctrl";
        if (code == 342) return "左Alt";
        if (code == 346) return "右Alt";
        if (code == 32) return "空格";
        if (code == 256) return "ESC";
        return "按键 " + code;
    }

    private int blockH(Setting<?> st) {
        return (st instanceof Setting.Num) ? H_NUM_ROW : H_BOOL_ROW;
    }

    private int contentHeight(Module m) {
        int h = H_KEY_ROW;
        for (Setting<?> st : m.settings) h += blockH(st);
        return h + H_RESET;
    }

    // ---------------- 交互 ----------------

    @Override
    public boolean mouseClicked(MouseButtonEvent e, boolean doubled) {
        Sanr.init();
        // 只响应左键：否则右键点开关/按钮也会触发
        if (e.button() != 0) return super.mouseClicked(e, doubled);
        int mx = (int) e.x();
        int my = (int) e.y();
        int x = x0();
        int y = y0();

        // 左栏：整行切页面（圆点只是指示，点了也是切页面）
        for (int i = 0; i < Sanr.MODULES.size(); i++) {
            int ry = rowY(i);
            if (mx >= x + 4 && mx <= x + RAIL_W - 4 && my >= ry - 1 && my <= ry + ROW_H + 1) {
                this.selected = i;
                sSelected = i;
                this.scrollY = 0f;
                dbg("rail click row=" + i + " mx=" + mx + " my=" + my + " rowY=" + ry
                    + " x0=" + x + " y0=" + y);
                return true;
            }
        }
        dbg("click mx=" + mx + " my=" + my + " x0=" + x + " y0=" + y + " sel=" + this.selected);

        Module m = module();
        if (m == null) return true;

        int cx = contentX();
        int cw = contentW();

        // 右上角总开关（设置页没有开关；命中区比图形大一圈，好点）
        if (!(m instanceof GuiConfig)
            && mx >= cx + cw - 52 && mx <= cx + cw + 4 && my >= y + 10 && my <= y + 42) {
            m.toggle();
            dbg("switch toggle " + m.id + " -> " + m.enabled);
            return true;
        }

        int top = areaTop();
        int bottom = areaBottom();
        if (my < top || my > bottom) return true;

        // 滚动条：按住拖动
        int totalH = contentHeight(m);
        int viewH = Math.max(1, bottom - top);
        if (totalH > viewH && isOnScrollBar(mx, my)) {
            int barH = scrollBarH(viewH, totalH);
            float max = Math.max(1f, totalH - viewH);
            int barY = top + (int) ((viewH - barH) * (this.scrollY / max));
            this.scrollDrag = true;
            this.scrollGrabDY = (my >= barY && my <= barY + barH) ? my - barY : barH / 2;
            scrollToBar(my);
            return true;
        }

        // 命中区要跟着换页动画的位移一起走，否则切页后头几帧点不准
        int cy = top - Math.round(this.scrollY) + Math.round((1f - this.pageAnim) * 12f);

        if (my >= cy && my <= cy + H_KEY_CARD) {
            this.binding = true;
            this.bindingModule = m;
            return true;
        }
        cy += H_KEY_ROW;

        for (Setting<?> s : m.settings) {
            if (s instanceof Setting.Bool b) {
                if (my >= cy + 4 && my <= cy + H_BOOL_CARD && mx >= cx + cw - 50 && mx <= cx + cw - 8) {
                    b.value = !b.value;
                    Sanr.save();
                    return true;
                }
                cy += H_BOOL_ROW;
            }
            else if (s instanceof Setting.Num n) {
                if (my >= cy + 4 && my <= cy + H_NUM_CARD + 2 && mx >= cx && mx <= cx + cw) {
                    this.dragging = n;
                    applySlider(n, mx, cx + 16, cw - 32);
                    return true;
                }
                cy += H_NUM_ROW;
            }
            else if (s instanceof Setting.Button btn) {
                // 整行可点（比按钮本身大一圈，好点）
                if (my >= cy + 2 && my <= cy + H_BOOL_CARD && mx >= cx && mx <= cx + cw) {
                    btn.press();
                    return true;
                }
                cy += H_BOOL_ROW;
            }
            else if (s instanceof Setting.Choice ch) {
                if (my >= cy && my <= cy + H_BOOL_CARD && mx >= cx && mx <= cx + cw) {
                    ch.next();
                    Sanr.save();
                    return true;
                }
                cy += H_BOOL_ROW;
            }
            else if (s instanceof Setting.ReadOnly) {
                cy += H_BOOL_ROW;
            }
        }
        if (my >= cy + 2 && my <= cy + 24 && mx >= cx && mx <= cx + 88) {
            m.resetSettings();
            return true;
        }
        return true;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent e, double dragX, double dragY) {
        if (this.scrollDrag) {
            scrollToBar((int) e.y());
            return true;
        }
        if (this.dragging != null) {
            applySlider(this.dragging, (int) e.x(), contentX() + 16, contentW() - 32);
            return true;
        }
        return super.mouseDragged(e, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent e) {
        if (this.scrollDrag) {
            this.scrollDrag = false;
            return true;
        }
        if (this.dragging != null) {
            this.dragging = null;
            Sanr.save();
            return true;
        }
        return super.mouseReleased(e);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double dx, double dy) {
        Module m = module();
        if (m != null) {
            int viewH = Math.max(1, areaBottom() - areaTop());
            float max = Math.max(0f, contentHeight(m) - viewH);
            if (max > 0f) {
                this.scrollY = Math.max(0f, Math.min(max, this.scrollY - (float) (dy * 22)));
                return true;
            }
        }
        return super.mouseScrolled(mx, my, dx, dy);
    }

    @Override
    public boolean keyPressed(net.minecraft.client.input.KeyEvent e) {
        if (this.binding && this.bindingModule != null) {
            int k = e.key();
            // 设置页的键是「打开界面」，不允许清空，否则会把自己锁在外面
            if (!(this.bindingModule instanceof GuiConfig) && k == 256) {
                this.bindingModule.keybind = 0;
            }
            else if (k != 256) {
                this.bindingModule.keybind = k;
            }
            this.binding = false;
            this.bindingModule = null;
            Sanr.save();
            return true;
        }
        return super.keyPressed(e);
    }

    private void applySlider(Setting.Num n, int mx, int trackX, int trackW) {
        float r = (mx - trackX) / (float) Math.max(1, trackW);
        r = Math.max(0f, Math.min(1f, r));
        n.set(n.min + (n.max - n.min) * r);
    }

    /** 临时诊断：点一下写一行日志，用来确认点击有没有到、命中哪一行 */
    private static void dbg(String s) {
        try {
            System.out.println("[sanr-gui] " + s);
        }
        catch (Throwable ignored) {
        }
    }
}
