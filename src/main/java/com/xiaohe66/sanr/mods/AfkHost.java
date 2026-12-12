package com.xiaohe66.sanr.mods;

import com.xiaohe66.sanr.Module;
import com.xiaohe66.sanr.Setting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;

/**
 * 挂机模式（房主）：只有一个档 —— 彻底档。
 *
 * <h2>做什么</h2>
 * 满足触发条件后：
 * <ol>
 *   <li><b>彻底停绘</b>：{@code GameRenderer.render} 每帧直接取消，客户端不出图，
 *       画面冻结在最后一帧，CPU/GPU 占用几乎归零</li>
 *   <li><b>服务端线程拉满优先级</b>：把集成服务端 tick 线程提到 MAX_PRIORITY，
 *       让系统优先把 CPU 分给服务端</li>
 * </ol>
 * 服务端 tick、局域网连接、区块/实体全部照常跑。
 *
 * <h2>唤醒</h2>
 * 按 ESC（KeyMixin）→ 立刻恢复画面。想要再停绘就把「彻底档」勾回来。
 *
 * <h2>不可逆保护</h2>
 * 退出世界 / 关游戏时会还原服务端线程优先级（AfkRestoreMixin + onTick 主菜单检测）。
 */
public class AfkHost extends Module {

    /** 触发条件 */
    private static final int TRIG_LAN = 0;      // 自己开房并已发布局域网
    private static final int TRIG_SINGLE = 1;   // 任何单人/开房
    private static final int TRIG_ALWAYS = 2;   // 一直

    /**
     * 渲染线程每帧只读这个字段（volatile 保证可见性）。
     *
     * <p>★ 不能直接读 {@code applied} / {@code Setting.Bool.value}：
     * 它们都在 tick 线程写、渲染线程读，且都不是 volatile —— JMM 下渲染线程
     * 可能一直看到旧值，表现就是"勾了彻底档却不生效"或"唤醒后还在黑屏"。
     */
    private static volatile boolean SUSPEND_RENDER = false;

    private static volatile AfkHost INSTANCE;

    public AfkHost() {
        super("afk-host", "挂机模式（房主）",
            "开房后彻底停掉客户端渲染，并把服务端 tick 线程优先级拉满。按 ESC 唤醒。");
        INSTANCE = this;

        add(new Setting.Choice("trigger", "触发条件", "什么时候生效。", TRIG_LAN,
            "仅开局域网时", "单人/开房时", "一直"));

        // ★ id 用 renderOff：配置按 id 存，换 id 才能让老存档里的值失效、走新默认 true
        add(new Setting.Bool("renderOff", "彻底档（完全停绘）",
            "取消每一帧的渲染：画面冻结、客户端几乎不占 CPU/GPU，\n"
            + "服务端 tick 和局域网照常。按 ESC 唤醒。", true));

        add(new Setting.Num("delaySec", "停绘延迟(秒)",
            "进入挂机后等几秒再停绘，给你反应时间（聊天栏会提示）。0 = 立刻。",
            3, 0, 15, true));

        add(new Setting.Bool("boostServer", "服务端线程拉满优先级",
            "把集成服务端 tick 线程的优先级提到最高（MAX_PRIORITY），\n"
            + "让系统优先把 CPU 分给服务端，而不是渲染线程。", true));

        add(new Setting.Bool("showChat", "聊天栏提示", "进入/退出挂机时在聊天栏说一句。", true));
    }

    // ---------------------------------------------------------------- 状态

    private boolean applied = false;
    /** 停绘生效的时刻（apply 时按「停绘延迟」算） */
    private volatile long suspendAtMs = 0L;

    /** 已拉高优先级的服务端线程；null = 没改过 */
    private Thread boostedThread = null;
    private int oldThreadPriority = Thread.NORM_PRIORITY;
    /** 拉优先级的重试计数（每 40 tick 试一次） */
    private int boostRetry = 0;

    @Override
    public void onEnable() {
        this.applied = false;
        SUSPEND_RENDER = false;
        // 实际应用交给 onTick：此时可能还在主菜单，没有服务端
    }

    @Override
    public void onDisable() {
        SUSPEND_RENDER = false;
        restore();
    }

    @Override
    public void onTick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.options == null) return;

        // 回到主菜单 / 退出世界：立刻收手
        if (this.applied && mc.player == null && mc.level == null) {
            restore();
            return;
        }

        boolean want = shouldApply(mc);
        if (want && !this.applied) apply(mc);
        else if (!want && this.applied) {
            restore();
            chat(mc, "§7[挂机] §f条件结束，已还原");
        }

        // 每 tick 刷新停绘状态（tick 20Hz，精度 50ms，够用）
        SUSPEND_RENDER = this.applied
            && bool("renderOff")
            && System.currentTimeMillis() >= this.suspendAtMs;

        // ★ apply 那一刻服务端线程可能还没起（刚开房），这里每 2 秒补试一次
        if (this.applied && this.boostedThread == null && bool("boostServer")) {
            if (++this.boostRetry >= 40) {
                this.boostRetry = 0;
                boostServerThread(mc);
            }
        }
    }

    /** 是否应该进入挂机状态 */
    private boolean shouldApply(Minecraft mc) {
        int t = num("trigger");
        if (t == TRIG_ALWAYS) return true;

        IntegratedServer srv = mc.getSingleplayerServer();
        boolean single = mc.hasSingleplayerServer() && srv != null;
        if (t == TRIG_SINGLE) return single;

        // TRIG_LAN：必须真的发布过局域网（端口开了）
        try {
            return single && srv.isPublished();
        }
        catch (Throwable ignored) {
            return false;
        }
    }

    private void apply(Minecraft mc) {
        this.applied = true;
        this.boostRetry = 0;

        boostServerThread(mc);

        int delay = num("delaySec");
        this.suspendAtMs = System.currentTimeMillis() + delay * 1000L;

        chat(mc, "§a[挂机] §f已进入挂机模式（服务端优先）");
        if (bool("renderOff")) {
            chat(mc, delay > 0
                ? "§e[挂机] §f" + delay + " 秒后彻底停绘（画面会冻住）—— §b按 ESC 可唤醒"
                : "§e[挂机] §f已彻底停绘（画面冻结）—— §b按 ESC 可唤醒");
        }
    }

    /** 把集成服务端的 tick 线程优先级提到最高 */
    private void boostServerThread(Minecraft mc) {
        if (!bool("boostServer") || this.boostedThread != null) return;
        try {
            if (mc.getSingleplayerServer() == null) return;
            Thread t = null;
            for (Thread th : Thread.getAllStackTraces().keySet()) {
                if (net.minecraft.server.MinecraftServer.SERVER_THREAD_NAME.equals(th.getName())) {
                    t = th;
                    break;
                }
            }
            if (t == null) return;
            this.oldThreadPriority = t.getPriority();
            if (t.getPriority() != Thread.MAX_PRIORITY) t.setPriority(Thread.MAX_PRIORITY);
            this.boostedThread = t;
        }
        catch (Throwable ignored) {
        }
    }

    /** 供 AfkRenderMixin 每帧查询：现在要不要彻底停绘 */
    public static boolean renderSuspended() {
        return SUSPEND_RENDER;
    }

    /** 供 AfkRestoreMixin 调用：游戏关闭前收手 */
    public static void restoreOnExit() {
        AfkHost m = INSTANCE;
        if (m != null && m.applied) m.restore();
    }

    /** 供 KeyMixin 调用：按 ESC 唤醒（停绘时画面是冻的，看不到界面） */
    public static void wakeUp() {
        AfkHost m = INSTANCE;
        if (m == null || !SUSPEND_RENDER) return;

        // ★ 先置静态位：渲染线程下一帧立刻恢复出图（volatile，无锁、不用排队）
        SUSPEND_RENDER = false;

        Minecraft mc = Minecraft.getInstance();
        // 设置值 / 存盘 / 聊天消息都走主线程：
        //   键盘回调不是主线程，直接写设置+写文件+碰世界状态会有竞态和卡顿。
        try {
            mc.execute(() -> {
                for (Setting<?> s : m.settings) {
                    if (s.id.equals("renderOff") && s instanceof Setting.Bool b) {
                        b.value = false;
                    }
                }
                com.xiaohe66.sanr.Sanr.save();
                m.chat(mc, "§e[挂机] §f已唤醒，画面恢复（服务端线程优先级保持拉满；再勾回「彻底档」可再次停绘）");
            });
        }
        catch (Throwable ignored) {
        }
    }

    /** 收手：清标志 + 还原服务端线程优先级 */
    private void restore() {
        if (!this.applied) return;
        this.applied = false;
        // ★ 必须在所有提前 return 之前清掉：下面 mc 为 null 时会直接 return，
        //   finally 不会执行 —— 那样 SUSPEND_RENDER 会永远停在 true（永久黑屏）。
        SUSPEND_RENDER = false;

        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return;

        this.boostRetry = 0;
        try {
            if (this.boostedThread != null) {
                this.boostedThread.setPriority(this.oldThreadPriority);
                this.boostedThread = null;
                this.oldThreadPriority = Thread.NORM_PRIORITY;
            }
        }
        catch (Throwable ignored) {
        }
        this.suspendAtMs = 0L;
    }

    // ---------------------------------------------------------------- 小工具

    private int num(String id) {
        for (Setting<?> s : this.settings) {
            if (s.id.equals(id) && s instanceof Setting.Num n) return (int) Math.round(n.value);
        }
        return 0;
    }

    private boolean bool(String id) {
        for (Setting<?> s : this.settings) {
            if (s.id.equals(id) && s instanceof Setting.Bool b) return b.value;
        }
        return false;
    }

    private void chat(Minecraft mc, String msg) {
        if (!bool("showChat") || mc.player == null) return;
        try {
            mc.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(msg));
        }
        catch (Throwable ignored) {
        }
    }
}
