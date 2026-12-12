package com.xiaohe66.sanr.mods;

import com.xiaohe66.sanr.Module;
import com.xiaohe66.sanr.Setting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 内存优化：定期清理进程工作集，降低任务管理器里显示的内存占用。
 * 功能与 Meteor 版 {@code MemoryOptimizer} 一一对应。
 *
 * <h2>原理</h2>
 * 调 Windows 的 {@code EmptyWorkingSet(GetCurrentProcess())}（PCL 启动器「内存优化」同款）：
 * 把物理页换出到页面文件，工作集立刻下降，内存并不丢。
 *
 * <h2>两种清理</h2>
 * <ul>
 *   <li><b>无感清理</b>：清系统 standby 缓存 + 其他进程工作集，★跳过游戏自己 →
 *       游戏一个页都不用重读，一帧都不卡。</li>
 *   <li><b>深度清理</b>：连游戏自己的工作集一起清，释放最多，但清完会卡一下
 *       （那些页要从磁盘读回来）。配「只在界面时优化」可把卡顿藏进背包/加载界面。</li>
 * </ul>
 *
 * <h2>★ 安全阀（2026-11-15 崩溃教训）</h2>
 * EmptyWorkingSet 只把页赶进 pagefile，<b>不释放 commit</b>。一次清掉几 GB
 * 而页面文件余量不足 → JVM 扩堆时 malloc 失败，进程被直接杀掉（没有 crash-report）。
 * 所以：清自己前必须满足「可用页面文件 &gt; 工作集 + 额外余量」，清的途中每 8 个进程复查一次。
 *
 * <p>原生调用用 JDK 25 的 FFM（{@code java.lang.foreign}），不需要额外依赖。
 */
public class MemoryOptimizer extends Module {

    // ---------------------------------------------------------------- 常量
    /** 自动清理的兜底间隔（毫秒）：间隔设得再小也不会比这更频繁 */
    private static final long MIN_CLEAN_GAP_MS = 60_000L;
    /** 手动按钮的最小间隔（毫秒）：只防手抖双击，不受安全阀影响 */
    private static final long MANUAL_GAP_MS = 2_000L;
    /** 可用物理内存低于此值一律拒绝（MB） */
    private static final double MIN_AVAIL_PHYS_MB = 1024.0;
    /** NtSetSystemInformation: SystemMemoryListInformation */
    private static final int SYSTEM_MEMORY_LIST_INFORMATION = 80;
    /** MemoryPurgeStandbyList：清空 standby 列表 */
    private static final int MEMORY_PURGE_STANDBY_LIST = 4;
    /** STATUS_PRIVILEGE_NOT_HELD */
    private static final int STATUS_PRIVILEGE_NOT_HELD = 0xC0000061;

    // ---------------------------------------------------------------- 设置（与 Meteor 版同名同义）
    private final Setting.Bool autoEnabled = add(new Setting.Bool(
        "auto", "启用自动清理",
        "总开关。关掉后只剩手动按钮，不会再自动清任何东西。\n"
            + "★ 关掉能消除「内存数字自己上下跳几十MB」—— 那是清理后系统重新读页。", true));

    private final Setting.Bool safetyEnabled = add(new Setting.Bool(
        "safety", "启用安全阀",
        "开（推荐）：页面文件/物理内存余量不足时拒绝清理，防止清完没内存可用而崩溃。\n"
            + "关：一个余量检查都不做，点了就清 —— ★有崩溃风险（只保留 2 秒防手抖间隔）。",
        true));

    private final Setting.Num minPageFileMB = add(new Setting.Num(
        "minPageFile", "页面文件安全线(MB)",
        "可用页面文件低于这个值就拒绝清理。默认 2560。\n调小 = 更敢清，但系统更接近吃紧。",
        2560, 0, 16384, true));

    private final Setting.Num selfTrimHeadroomMB = add(new Setting.Num(
        "selfHeadroom", "自清额外余量(MB)",
        "清游戏自己的工作集时，要求「页面文件余量 > 工作集 + 这个值」。默认 1024。",
        1024, 0, 8192, true));

    private final Setting.Num trimMaxProcesses = add(new Setting.Num(
        "trimMax", "最多清几个进程",
        "一次清理最多处理多少个其他进程。默认 32（保守）。\n"
            + "★ 调大能清出更多，但一次清太多会把大量页赶进 pagefile。",
        32, 1, 512, true));

    private final Setting.Num intervalSec = add(new Setting.Num(
        "interval", "自动优化间隔(秒)",
        "每隔多少秒检查一次要不要清理。0 = 关闭自动，只用手动按钮。",
        300, 0, 3600, true));

    private final Setting.Choice cleanMode = add(new Setting.Choice(
        "mode", "定期清理方式",
        "【无感清理（不卡）】清系统缓存 + 其他进程工作集，跳过游戏自己 → 一帧都不卡。\n"
            + "【深度清理（会卡）】清游戏自己的工作集，释放量最大，但会卡一下。",
        0, "无感清理（不卡）", "深度清理（会卡）"));

    private final Setting.Bool safeOnly = add(new Setting.Bool(
        "safeOnly", "只在界面时优化",
        "★ 只对「深度清理」生效。开：只在打开背包/暂停菜单/设置/加载中时清，\n"
            + "游戏里到点就一直等你打开界面 —— 玩的时候不卡，清理量一点不少。", true));

    private final Setting.Bool gcBefore = add(new Setting.Bool(
        "gcBefore", "优化前先 GC",
        "先让 JVM 回收垃圾再清工作集 —— 换出的量更实在。GC 在后台线程跑，不占游戏线程。", true));

    private final Setting.ReadOnly statusText = add(new Setting.ReadOnly(
        "status", "当前占用",
        "只读显示：本进程当前工作集（任务管理器里看到的那个数）。",
        this::statusString));

    private final Setting.Bool chatFeedback = add(new Setting.Bool(
        "chat", "聊天栏提示",
        "每次优化后在聊天栏报告省下了多少内存。", true));

    private final Setting.Bool trimOthers = add(new Setting.Bool(
        "others", "同时清其他进程工作集",
        "照新境盒的做法：枚举所有进程清空物理工作集，★跳过游戏自己，所以游戏不卡。\n"
            + "清理量比只清系统缓存大很多（几百 MB ~ 数 GB）。\n"
            + "需要管理员权限，否则只能清到同会话的进程。", true));

    private final Setting.Button optimizeNowBtn = add(new Setting.Button(
        "optNow", "立即优化",
        "马上执行一次「深度清理」—— 清本进程工作集。", "立即优化",
        () -> optimizeNow(true)));

    private final Setting.Button cleanCacheBtn = add(new Setting.Button(
        "cleanCache", "清理系统缓存（不卡）",
        "清空系统 standby 缓存 + 其他进程工作集。不碰游戏自己，所以不卡。\n"
            + "需要管理员权限。", "清理系统缓存",
        () -> cleanSystemCache(true)));

    private final Setting.Button btnRestartAsAdmin = add(new Setting.Button(
        "restartAdmin", "以管理员重启游戏",
        "弹 UAC 后用管理员权限重启。当前游戏会先保存世界再退出。", "以管理员重启",
        MemoryOptimizer::restartAsAdmin));

    private final Setting.Button btnPermAdmin = add(new Setting.Button(
        "permAdmin", "永久以管理员运行",
        "给当前 javaw.exe 写入「以管理员身份运行」标记（HKCU 注册表）。\n"
            + "之后每次启动都会弹 UAC，点「是」即可。", "设为永久",
        () -> runReg(true)));

    private final Setting.Button btnCancelPermAdmin = add(new Setting.Button(
        "cancelAdmin", "取消永久管理员",
        "删除「以管理员身份运行」标记，恢复普通启动。", "取消",
        () -> runReg(false)));

    private final Setting.Button btnRestartGame = add(new Setting.Button(
        "restart", "重启游戏",
        "正常保存世界并退出，然后自动重新启动（不改权限）。", "重启游戏",
        MemoryOptimizer::restartGame));

    // ---------------------------------------------------------------- 后台线程
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sanr-memopt");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private final AtomicBoolean busyCache = new AtomicBoolean(false);

    // ---------------------------------------------------------------- 状态
    /** 上一次「真正清理完成」的时间（手动/自动共用，用于 60 秒连点保护） */
    private volatile long lastCleanMs = 0;
    /** 上一次「发起清理」的时间（只用于自动模式的间隔计时，不参与连点保护） */
    private volatile long lastAttemptMs = 0;
    private volatile long lastWarnMs = 0;
    private volatile long lastStatusMs = 0;
    private volatile double lastBeforeMB = -1;
    private volatile String cachedStatus = "未初始化";
    /** 原生初始化失败后的重试节流（避免每 tick 重试 → 每秒 20 次符号查找） */
    private volatile long lastNativeTryMs = 0;
    private static final long NATIVE_RETRY_MS = 30_000L;

    // ---------------------------------------------------------------- 原生句柄
    private Arena arena;
    private MethodHandle hEmptyWorkingSet;
    private MethodHandle hGetProcessMemoryInfo;
    private MethodHandle hOpenProcess;
    private MethodHandle hCloseHandle;
    private MethodHandle hGlobalMemoryStatus;
    private MethodHandle hNtSetSystemInformation;
    private MethodHandle hSetFileCacheSize;
    private MethodHandle hOpenProcessToken;
    private MethodHandle hLookupPrivilegeValue;
    private MethodHandle hAdjustTokenPrivileges;
    private MethodHandle hShellExecute;
    private MethodHandle hGetCommandLine;
    private MethodHandle hCommandLineToArgv;
    private MemorySegment memBuf;
    private MemorySegment memStatusBuf;
    private long hProcess;
    private boolean nativeReady = false;
    private boolean privProfile = false;
    private boolean privQuota = false;
    private String nativeError = null;

    public MemoryOptimizer() {
        super("memory", "内存优化",
            "定期清理进程工作集，降低任务管理器里的内存占用（同 PCL 的「内存优化」）。");
    }

    // ---------------------------------------------------------------- 生命周期

    @Override
    public void onEnable() {
        this.lastAttemptMs = 0;      // 刚开启：从头计一个间隔，不要立刻清
        if (!this.nativeReady) initNative();
        refreshStatus(true);
    }

    @Override
    public void onTick() {
        if (!this.nativeReady && !initNative()) return;

        refreshStatus(false);

        if (!this.autoEnabled.value) return;
        int sec = (int) Math.round(this.intervalSec.value);
        if (sec <= 0) return;

        long now = System.currentTimeMillis();
        // 刚启动/刚启用：先把计时起点定在现在，等满一个间隔再清
        if (this.lastAttemptMs == 0) {
            this.lastAttemptMs = now;
            return;
        }
        // ★ 这里必须用 lastAttemptMs：以前写的是 lastCleanMs，而下面提交任务后立刻
        // 把 lastCleanMs 设为 now，后台线程再查连点保护时看到「刚清理过 0 秒」，
        // 于是自动清理每次都被自己的保护拦掉、永远不执行。
        if (now - this.lastAttemptMs < sec * 1000L) return;

        boolean deep = this.cleanMode.is(1);
        if (deep && this.safeOnly.value && !isSafeMoment()) return;

        boolean dispatched = deep ? optimizeNow(false) : cleanSystemCache(false);
        if (dispatched) this.lastAttemptMs = now;
    }

    /** 现在是不是「清理不会影响你玩」的时刻 */
    private boolean isSafeMoment() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null) return true;      // 标题界面 / 加载中
            return mc.gui.screen() != null;         // 开着任意界面
        }
        catch (Throwable t) {
            return false;
        }
    }

    // ---------------------------------------------------------------- 深度清理（清自己）

    /** @return 任务是否成功提交（busy / 原生不可用时为 false） */
    public boolean optimizeNow(boolean manual) {
        if (!this.nativeReady && !initNative()) {
            chat("§c[内存] §f不可用：" + this.nativeError);
            return false;
        }
        if (!this.busy.compareAndSet(false, true)) return false;

        WORKER.submit(() -> {
            try {
                doOptimize(manual);
            }
            catch (Throwable t) {
                log("优化异常: " + t);
            }
            finally {
                this.busy.set(false);
            }
        });
        return true;
    }

    private void doOptimize(boolean manual) throws Throwable {
        double before = readWorkingSetMB();

        // 连点（手动 2 秒 / 自动 60 秒）先查，避免同时命中余量检查时给出误导性的原因
        String blocked = gapCheck(manual);
        if (blocked != null) {
            warnThrottle(blocked);
            return;
        }
        blocked = valveCheck(true, before);
        if (blocked != null) {
            warnValve(blocked);
            return;
        }

        if (this.gcBefore.value) {
            System.gc();
            Thread.sleep(60L);          // 后台线程，不卡游戏
        }

        int ok = (int) this.hEmptyWorkingSet.invoke(this.hProcess);
        if (ok == 0) {
            log("EmptyWorkingSet 返回失败");
            chat("§c[内存] §f清理失败");
            return;
        }

        // 成功才算一次清理（失败不该占用 60 秒的连点保护）
        this.lastCleanMs = System.currentTimeMillis();
        double after = readWorkingSetMB();
        this.lastBeforeMB = before;

        log("深度清理：" + fmt(before) + " → " + fmt(after));
        if (this.chatFeedback.value && before > 0 && after >= 0) {
            double freed = before - after;
            chat(freed > 1.0
                ? String.format(Locale.ROOT, "§7[内存] §f已优化：§e%s §7→ §a%s §8（释放 %s）",
                    fmt(before), fmt(after), fmt(freed))
                : String.format(Locale.ROOT, "§7[内存] §f已优化：当前 %s §8（没什么可释放的）", fmt(after)));
        }
        refreshStatus(true);
    }

    // ---------------------------------------------------------------- 无感清理（清系统缓存 + 别人）

    /** @return 任务是否成功提交（busy / 原生不可用时为 false） */
    public boolean cleanSystemCache(boolean manual) {
        if (!this.nativeReady && !initNative()) {
            chat("§c[内存] §f不可用：" + this.nativeError);
            return false;
        }
        if (this.hNtSetSystemInformation == null || this.hOpenProcessToken == null) {
            chat("§c[内存] §f清系统缓存不可用：" + this.nativeError);
            return false;
        }
        if (!this.busyCache.compareAndSet(false, true)) return false;

        WORKER.submit(() -> {
            try {
                String blocked = gapCheck(manual);
                if (blocked != null) {
                    warnThrottle(blocked);
                    return;
                }
                blocked = valveCheck(false, 0);
                if (blocked != null) {
                    warnValve(blocked);
                    return;
                }

                double before = readAvailableMB();
                int rc = purgeStandbyList();
                reclaimFileCache();

                int trimmed;
                String extra;
                if (!this.trimOthers.value) {
                    trimmed = -1;
                    extra = "，§e未清其他进程§8（开关没开）";
                }
                else {
                    trimmed = trimOtherWorkingSets();
                    if (trimmed > 0) extra = String.format("，另清 %d 个进程的工作集", trimmed);
                    else if (trimmed == 0) extra = "，§e其他进程工作集都是空的§8";
                    else extra = "，§c清其他进程失败§8（多半是权限不足）";
                }
                this.lastCleanMs = System.currentTimeMillis();
                double after = readAvailableMB();

                String msg;
                if (rc == STATUS_PRIVILEGE_NOT_HELD) {
                    msg = "§c[内存] 清系统缓存需要管理员权限 §8（用「以管理员重启游戏」）" + extra;
                }
                else if (rc != 0) {
                    msg = String.format(Locale.ROOT, "§c[内存] 清系统缓存失败：0x%08X", rc) + extra;
                }
                else if (before > 0 && after >= 0) {
                    msg = String.format(Locale.ROOT,
                        "§7[内存] §f清理完成：可用 §e%s §7→ §a%s §8（+%s%s，游戏不卡）",
                        fmt(before), fmt(after), fmt(after - before), extra);
                }
                else {
                    msg = "§7[内存] §f清理完成" + extra + " §8（游戏工作集未动，所以不卡）";
                }

                log("无感清理 rc=" + rc + " trimmed=" + trimmed);
                if (this.chatFeedback.value) chat(msg);
                refreshStatus(true);
            }
            catch (Throwable t) {
                log("清系统缓存异常: " + t);
            }
            finally {
                this.busyCache.set(false);
            }
        });
        return true;
    }

    /** 清空 standby 列表（系统文件缓存页，不属于任何进程 → 不产生缺页、不卡） */
    private int purgeStandbyList() throws Throwable {
        if (!this.privProfile) {
            this.privProfile = enablePrivilege("SeProfileSingleProcessPrivilege");
            log("SeProfileSingleProcessPrivilege 启用=" + this.privProfile);
        }
        if (!this.privProfile) return STATUS_PRIVILEGE_NOT_HELD;

        // SYSTEM_MEMORY_LIST_COMMAND { ULONG Command; } —— 命令值在偏移 0
        MemorySegment cmd = this.arena.allocate(8, 8);
        cmd.fill((byte) 0);
        cmd.set(ValueLayout.JAVA_INT, 0, MEMORY_PURGE_STANDBY_LIST);
        return (int) this.hNtSetSystemInformation.invoke(
            SYSTEM_MEMORY_LIST_INFORMATION, cmd, 8);
    }

    /** 压低系统文件缓存上限再放开 */
    private void reclaimFileCache() {
        try {
            if (this.hSetFileCacheSize == null) return;
            if (!this.privQuota) {
                this.privQuota = enablePrivilege("SeIncreaseQuotaPrivilege");
                log("SeIncreaseQuotaPrivilege 启用=" + this.privQuota);
            }
            if (!this.privQuota) return;

            int a = (int) this.hSetFileCacheSize.invoke(-1L, -1L, 0);
            Thread.sleep(400L);
            int b = (int) this.hSetFileCacheSize.invoke(-1L, -1L, 1);
            log("SetSystemFileCacheSize " + a + "/" + b);
        }
        catch (Throwable t) {
            log("SetSystemFileCacheSize 异常: " + t);
        }
    }

    /**
     * 清「其他进程」的工作集。
     *
     * <p>★ 必须跳过本进程：清自己的话游戏每块内存下次访问都要从 pagefile 重读，直接卡几分钟。
     */
    private int trimOtherWorkingSets() {
        if (this.hOpenProcess == null || this.hCloseHandle == null
            || this.hEmptyWorkingSet == null || this.hGetProcessMemoryInfo == null) {
            return -1;
        }
        try {
            enablePrivilege("SeDebugPrivilege");

            final long self = ProcessHandle.current().pid();
            List<Long> pids = new ArrayList<>();
            try {
                ProcessHandle.allProcesses().forEach(ph -> {
                    long pid = ph.pid();
                    if (pid > 0 && pid != self && pid <= 0xFFFFFFFFL) pids.add(pid);
                });
            }
            catch (Throwable t) {
                log("枚举进程失败: " + t);
                return -1;
            }

            // 先按工作集降序 —— 否则名额会被一堆小进程吃光，浏览器那种大户排不到
            List<long[]> cand = new ArrayList<>();
            for (long pidL : pids) {
                long h = (long) this.hOpenProcess.invoke(0x0400 | 0x1000, 0, (int) pidL);
                if (h == 0) continue;
                try {
                    MemorySegment mc = this.arena.allocate(80, 8);
                    mc.set(ValueLayout.JAVA_INT, 0, 80);
                    if ((int) this.hGetProcessMemoryInfo.invoke(h, mc, 80) != 0) {
                        long ws = mc.get(ValueLayout.JAVA_LONG, 16);
                        if (ws > 0) cand.add(new long[]{pidL, ws});
                    }
                }
                finally {
                    close(h);
                }
            }
            cand.sort((a, b) -> Long.compare(b[1], a[1]));

            int max = Math.max(1, (int) Math.round(this.trimMaxProcesses.value));
            double minPage = this.minPageFileMB.value;
            boolean valve = this.safetyEnabled.value;
            int done = 0;
            for (long[] c : cand) {
                if (done >= max) break;
                // 每清 8 个复查一次余量，掉下去就立刻收手（安全阀关掉就不查）
                if (valve && (done & 7) == 7) {
                    double[] st = readMemStatusMB();
                    if (st != null && st[1] >= 0 && st[1] < minPage) break;
                }
                long h = (long) this.hOpenProcess.invoke(0x0100 | 0x1000, 0, (int) c[0]);
                if (h == 0) continue;
                try {
                    if ((int) this.hEmptyWorkingSet.invoke(h) != 0) done++;
                }
                finally {
                    close(h);
                }
            }
            log("清理其他进程工作集：" + done + "/" + pids.size()
                + "（候选 " + cand.size() + "，上限 " + max + "）");
            return done;
        }
        catch (Throwable t) {
            log("清工作集失败: " + t);
            return -1;
        }
    }

    private void close(long handle) {
        try {
            this.hCloseHandle.invoke(handle);
        }
        catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- 安全阀 / 连点

    /**
     * 安全阀：只负责「余量够不够」。
     *
     * <p>★ 关掉 = 这里一个检查都不做（想清就清）。以前把连点保护也塞在这里，
     * 结果关掉安全阀后照样被拦，提示还写着「安全阀拦截」—— 看起来就是开关没用。
     *
     * @param selfTrim 是否要清游戏自己的工作集（换出量最大，额外查工作集大小）
     * @param wsMB     本进程当前工作集（MB），selfTrim=true 时有效
     */
    private String valveCheck(boolean selfTrim, double wsMB) {
        if (!this.safetyEnabled.value) return null;

        double[] ms = readMemStatusMB();
        if (ms == null) return null;
        double availPhys = ms[0], availPage = ms[1];
        double minPage = this.minPageFileMB.value;
        if (availPage >= 0 && availPage < minPage) {
            return String.format(Locale.ROOT,
                "系统可用页面文件只剩 %.0f MB（安全线 %.0f MB）", availPage, minPage);
        }
        if (availPhys >= 0 && availPhys < MIN_AVAIL_PHYS_MB) {
            return String.format(Locale.ROOT, "系统可用物理内存只剩 %.0f MB", availPhys);
        }
        double headroom = this.selfTrimHeadroomMB.value;
        if (selfTrim && wsMB > 0 && availPage >= 0 && wsMB + headroom > availPage) {
            return String.format(Locale.ROOT,
                "本进程工作集 %.0f MB，页面文件余量只有 %.0f MB"
                    + "（清了会把系统挤爆；把「自清额外余量」调小或关掉安全阀可放行）",
                wsMB, availPage);
        }
        return null;
    }

    /**
     * 连点保护：手动点击 2 秒内不重复，自动清理仍按 60 秒兜底。
     *
     * <p>和上面的安全阀是两件事 —— 关掉安全阀也不会关掉它（防的是手抖，不是内存）。
     */
    private String gapCheck(boolean manual) {
        long now = System.currentTimeMillis();
        long min = manual ? MANUAL_GAP_MS : MIN_CLEAN_GAP_MS;
        long gap = now - this.lastCleanMs;
        if (this.lastCleanMs > 0 && gap >= 0 && gap < min) {
            return String.format(Locale.ROOT, "距上次清理才 %.1f 秒（最短间隔 %.1f 秒）",
                gap / 1000.0, min / 1000.0);
        }
        return null;
    }

    private void warnValve(String reason) {
        if (!warnOnce()) return;
        log("安全阀拦截：" + reason);
        chat("§c[内存] §f安全阀拦截：§e" + reason
            + " §8（不需要这些检查就把「启用安全阀」关掉）");
    }

    private void warnThrottle(String reason) {
        if (!warnOnce()) return;
        log("连点保护：" + reason);
        chat("§7[内存] §f操作太快：§e" + reason);
    }

    /** 提示 10 秒节流，避免自动清理每 tick 刷屏 */
    private boolean warnOnce() {
        long now = System.currentTimeMillis();
        if (now - this.lastWarnMs < 10_000L) return false;
        this.lastWarnMs = now;
        return true;
    }

    // ---------------------------------------------------------------- 状态显示

    private String statusString() {
        refreshStatus(false);
        return this.cachedStatus;
    }

    private void refreshStatus(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - this.lastStatusMs < 2000L) return;
        this.lastStatusMs = now;

        if (!this.nativeReady) {
            // 模块没开时 onTick 不会跑，这里补一次初始化（内部有 30 秒节流）
            initNative();
            if (!this.nativeReady) {
                this.cachedStatus = this.nativeError == null
                    ? "未初始化" : "不可用：" + this.nativeError;
                return;
            }
        }
        double mb = readWorkingSetMB();
        if (mb < 0) {
            this.cachedStatus = "读取失败";
            return;
        }
        String s = fmt(mb);
        if (this.lastBeforeMB > 0 && this.lastCleanMs > 0 && now - this.lastCleanMs < 15000L) {
            s = s + "（上次优化前 " + fmt(this.lastBeforeMB) + "）";
        }
        else {
            int sec = (int) Math.round(this.intervalSec.value);
            long since = Math.max(this.lastCleanMs, this.lastAttemptMs);
            if (this.cleanMode.is(1) && this.safeOnly.value && sec > 0
                && now - since >= sec * 1000L) {
                s = s + "（到点，等你打开界面再清）";
            }
        }
        this.cachedStatus = s;
    }

    // ---------------------------------------------------------------- 重启 / 提权

    /** javaw.exe 路径 */
    private static String javawPath() {
        try {
            String home = System.getProperty("java.home");
            if (home != null) {
                java.io.File f = new java.io.File(home, "bin/javaw.exe");
                if (f.exists()) return f.getAbsolutePath();
                f = new java.io.File(home, "bin/java.exe");
                if (f.exists()) return f.getAbsolutePath();
            }
            return ProcessHandle.current().info().command().orElse(null);
        }
        catch (Throwable t) {
            return null;
        }
    }

    /** 给当前 javaw.exe 写/删「以管理员身份运行」标记（HKCU，不需要管理员权限） */
    private static void runReg(boolean add) {
        try {
            String javaw = javawPath();
            if (javaw == null) {
                log("拿不到 javaw 路径");
                return;
            }
            String key = "HKCU\\Software\\Microsoft\\Windows NT\\CurrentVersion"
                + "\\AppCompatFlags\\Layers";
            String javaExe = javaw.replace("javaw.exe", "java.exe");
            List<String> exes = new ArrayList<>();
            exes.add(javaw);
            if (!javaExe.equals(javaw)) exes.add(javaExe);

            for (String exe : exes) {
                ProcessBuilder pb = add
                    ? new ProcessBuilder("reg", "add", key, "/v", exe,
                        "/t", "REG_SZ", "/d", "RUNASADMIN", "/f")
                    : new ProcessBuilder("reg", "delete", key, "/v", exe, "/f");
                pb.redirectErrorStream(true);
                int c = pb.start().waitFor();
                log("注册表 " + (add ? "写入" : "删除") + " " + exe + " 退出码=" + c);
            }
            chat(add
                ? "§7[内存] §a已设为永久以管理员运行 —— 下次启动 UAC 点「是」"
                : "§7[内存] §a已取消永久管理员标记");
        }
        catch (Throwable t) {
            log("注册表操作失败: " + t);
            chat("§c[内存] §f注册表操作失败: " + t);
        }
    }

    /** 重启游戏：看门狗 bat 等旧进程退出后再拉起，避免两个实例抢 gameDir */
    private static void restartGame() {
        try {
            String[] argv = launchArgv();
            if (argv == null || argv.length == 0) {
                log("拿不到启动命令行");
                chat("§c[内存] §f拿不到启动命令行");
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < argv.length; i++) {
                if (i > 0) sb.append(' ');
                sb.append(quoteWinArg(argv[i]));
            }
            String fullCmd = sb.toString();
            long oldPid = ProcessHandle.current().pid();

            java.io.File bat = java.io.File.createTempFile("sanr-restart-", ".bat");
            String script = "@echo off\r\n"
                + "setlocal disabledelayedexpansion\r\n"
                + "set \"OLDPID=" + oldPid + "\"\r\n"
                + ":wait\r\n"
                + "tasklist /FI \"PID eq %OLDPID%\" /NH 2>nul | find \"%OLDPID%\" >nul\r\n"
                + "if not errorlevel 1 (\r\n"
                + "  ping -n 2 127.0.0.1 >nul\r\n"
                + "  goto wait\r\n"
                + ")\r\n"
                + "start \"\" " + fullCmd.replace("%", "%%") + "\r\n"
                + "del \"%~f0\"\r\n";
            java.nio.charset.Charset cs;
            try { cs = java.nio.charset.Charset.forName("GBK"); }
            catch (Throwable t) { cs = StandardCharsets.UTF_8; }
            try (java.io.OutputStream os = new java.io.FileOutputStream(bat)) {
                os.write(script.getBytes(cs));
            }

            boolean ok = shellExec(bat.getAbsolutePath(), "", null);
            log("重启 bat=" + bat + " 旧PID=" + oldPid + " 启动=" + ok);
            if (!ok) {
                chat("§c[内存] §f启动重启脚本失败");
                return;
            }
            chat("§7[内存] §a正在保存并退出，退出后自动重新启动…");
            stopGame();
        }
        catch (Throwable t) {
            log("重启失败: " + t);
            chat("§c[内存] §f重启失败: " + t);
        }
    }

    /** 以管理员权限重启（UAC） */
    private static void restartAsAdmin() {
        try {
            String[] argv = launchArgv();
            if (argv == null || argv.length == 0) {
                chat("§c[内存] §f拿不到启动命令行");
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i < argv.length; i++) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(quoteWinArg(argv[i]));
            }
            String dir = new java.io.File(argv[0]).getParent();
            if (shellExecRunAs(argv[0], sb.toString(), dir)) {
                chat("§7[内存] §a管理员进程已启动，游戏即将保存退出");
                stopGame();
            }
            else {
                chat("§c[内存] §f提权取消或失败（UAC 被拒绝？）");
            }
        }
        catch (Throwable t) {
            log("提权重启失败: " + t);
        }
    }

    /** ★ 只能用 stop()：close() 会立刻销毁渲染设备，主循环还在跑 → Vulkan 崩溃 */
    private static void stopGame() {
        try {
            Minecraft.getInstance().stop();
        }
        catch (Throwable t) {
            log("stop() 失败，退回 exit: " + t);
            System.exit(0);
        }
    }

    /** 取当前进程命令行（按 Windows 引号规则拆），空格路径才不会被拆碎 */
    private static String[] launchArgv() {
        try {
            Arena arena = Arena.ofAuto();
            Linker linker = Linker.nativeLinker();
            SymbolLookup k32 = SymbolLookup.libraryLookup("kernel32", arena);
            SymbolLookup sh32 = SymbolLookup.libraryLookup("shell32", arena);

            var getCmd = linker.downcallHandle(
                k32.find("GetCommandLineW").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.ADDRESS));
            var toArgv = linker.downcallHandle(
                sh32.find("CommandLineToArgvW").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.ADDRESS,
                    ValueLayout.ADDRESS, ValueLayout.ADDRESS));

            MemorySegment raw = (MemorySegment) getCmd.invoke();
            if (raw.address() == 0) return null;

            MemorySegment argc = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment arr = (MemorySegment) toArgv.invoke(raw, argc);
            if (arr.address() == 0) return null;

            int n = argc.get(ValueLayout.JAVA_INT, 0);
            if (n <= 0) return null;
            arr = arr.reinterpret((long) n * 8L);

            String[] out = new String[n];
            for (int i = 0; i < n; i++) {
                MemorySegment p = arr.get(ValueLayout.ADDRESS, (long) i * 8L);
                out[i] = p.reinterpret(65536).getString(0, StandardCharsets.UTF_16LE);
            }
            return out;
        }
        catch (Throwable t) {
            log("读取命令行失败: " + t);
            return null;
        }
    }

    private static String quoteWinArg(String a) {
        if (a == null || a.isEmpty()) return "\"\"";
        if (a.indexOf(' ') < 0 && a.indexOf('\t') < 0 && a.indexOf('"') < 0) return a;
        return '"' + a.replace("\"", "\\\"") + '"';
    }

    /** ShellExecuteW(open) —— 交给资源管理器启动，进程不在当前 JVM 树里 */
    private static boolean shellExec(String file, String args, String dir) {
        return shellExecute("open", file, args, dir);
    }

    /** ShellExecuteW(runas) —— 弹 UAC */
    private static boolean shellExecRunAs(String file, String args, String dir) {
        return shellExecute("runas", file, args, dir);
    }

    private static boolean shellExecute(String verb, String file, String args, String dir) {
        try {
            Arena arena = Arena.ofAuto();
            Linker linker = Linker.nativeLinker();
            SymbolLookup sh = SymbolLookup.libraryLookup("shell32", arena);
            MethodHandle h = linker.downcallHandle(
                sh.find("ShellExecuteW").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG,
                    ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                    ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));

            MemorySegment v = arena.allocateFrom(verb, StandardCharsets.UTF_16LE);
            MemorySegment f = arena.allocateFrom(file, StandardCharsets.UTF_16LE);
            MemorySegment a = args == null || args.isEmpty()
                ? MemorySegment.NULL : arena.allocateFrom(args, StandardCharsets.UTF_16LE);
            MemorySegment d = dir == null || dir.isEmpty()
                ? MemorySegment.NULL : arena.allocateFrom(dir, StandardCharsets.UTF_16LE);
            // SW_SHOWNORMAL = 1；> 32 表示成功
            long r = (long) h.invoke(MemorySegment.NULL, v, f, a, d, 1);
            return r > 32;
        }
        catch (Throwable t) {
            log("ShellExecuteW 失败: " + t);
            return false;
        }
    }

    // ---------------------------------------------------------------- 原生初始化

    private boolean initNative() {
        if (this.nativeReady) return true;
        // 失败后 30 秒内不再重试：onTick 每刻都会调到这里，不节流的话
        // 一次失败后会变成每秒 20 次符号查找
        long nowMs = System.currentTimeMillis();
        if (this.lastNativeTryMs != 0 && nowMs - this.lastNativeTryMs < NATIVE_RETRY_MS) {
            return false;
        }
        this.lastNativeTryMs = nowMs;

        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            this.nativeError = "仅支持 Windows";
            return false;
        }
        try {
            this.arena = Arena.ofAuto();
            Linker linker = Linker.nativeLinker();
            SymbolLookup kernel32 = SymbolLookup.libraryLookup("kernel32", this.arena);
            SymbolLookup psapi = SymbolLookup.libraryLookup("psapi", this.arena);
            SymbolLookup ntdll = SymbolLookup.libraryLookup("ntdll", this.arena);
            SymbolLookup advapi32 = SymbolLookup.libraryLookup("advapi32", this.arena);

            MethodHandle getCurrentProcess = linker.downcallHandle(
                kernel32.find("GetCurrentProcess").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG));
            this.hProcess = (long) getCurrentProcess.invoke();

            this.hEmptyWorkingSet = linker.downcallHandle(
                psapi.find("EmptyWorkingSet").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG));
            this.hGetProcessMemoryInfo = linker.downcallHandle(
                psapi.find("GetProcessMemoryInfo").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT,
                    ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            this.hOpenProcess = linker.downcallHandle(
                kernel32.find("OpenProcess").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG,
                    ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            this.hCloseHandle = linker.downcallHandle(
                kernel32.find("CloseHandle").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG));
            this.hGlobalMemoryStatus = linker.downcallHandle(
                kernel32.find("GlobalMemoryStatusEx").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            this.hNtSetSystemInformation = linker.downcallHandle(
                ntdll.find("NtSetSystemInformation").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT,
                    ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            this.hSetFileCacheSize = linker.downcallHandle(
                kernel32.find("SetSystemFileCacheSize").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT,
                    ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT));
            this.hOpenProcessToken = linker.downcallHandle(
                advapi32.find("OpenProcessToken").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT,
                    ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            this.hLookupPrivilegeValue = linker.downcallHandle(
                advapi32.find("LookupPrivilegeValueW").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT,
                    ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            this.hAdjustTokenPrivileges = linker.downcallHandle(
                advapi32.find("AdjustTokenPrivileges").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT,
                    ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                    ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));

            this.memBuf = this.arena.allocate(80, 8);
            this.memStatusBuf = this.arena.allocate(64, 8);
            this.nativeReady = true;
            this.nativeError = null;
            log("原生接口初始化成功");
            return true;
        }
        catch (Throwable t) {
            this.nativeReady = false;
            this.nativeError = String.valueOf(t);
            log("原生接口初始化失败: " + t);
            return false;
        }
    }

    /** 显式启用特权（管理员默认只是「持有」，不调这个就是 STATUS_PRIVILEGE_NOT_HELD） */
    private boolean enablePrivilege(String name) {
        long tokenHandle = 0;
        try {
            if (this.hOpenProcessToken == null) return false;

            MemorySegment token = this.arena.allocate(8, 8);
            if ((int) this.hOpenProcessToken.invoke(
                this.hProcess, 0x0020 | 0x0008, token) == 0) {
                return false;
            }
            tokenHandle = token.get(ValueLayout.JAVA_LONG, 0);

            MemorySegment luid = this.arena.allocate(8, 8);
            MemorySegment nm = this.arena.allocateFrom(name, StandardCharsets.UTF_16LE);
            if ((int) this.hLookupPrivilegeValue.invoke(MemorySegment.NULL, nm, luid) == 0) {
                return false;
            }

            // TOKEN_PRIVILEGES { DWORD count; LUID luid; DWORD attributes; }
            MemorySegment tp = this.arena.allocate(16, 8);
            tp.fill((byte) 0);
            tp.set(ValueLayout.JAVA_INT, 0, 1);
            tp.set(ValueLayout.JAVA_INT, 4, luid.get(ValueLayout.JAVA_INT, 0));
            tp.set(ValueLayout.JAVA_INT, 8, luid.get(ValueLayout.JAVA_INT, 4));
            tp.set(ValueLayout.JAVA_INT, 12, 2);        // SE_PRIVILEGE_ENABLED
            return (int) this.hAdjustTokenPrivileges.invoke(
                tokenHandle, 0, tp, 0, MemorySegment.NULL, MemorySegment.NULL) != 0;
        }
        catch (Throwable t) {
            log("启用特权 " + name + " 失败: " + t);
            return false;
        }
        finally {
            // ★ 原来不关：trimOtherWorkingSets 每次清理都调一次 SeDebugPrivilege，
            // 等于每次泄漏一个令牌句柄
            if (tokenHandle != 0) close(tokenHandle);
        }
    }

    /** 本进程工作集（MB）。PROCESS_MEMORY_COUNTERS.WorkingSetSize 在 64 位偏移 16 */
    private synchronized double readWorkingSetMB() {
        try {
            MemorySegment b = this.memBuf;
            if (b == null) return -1;
            b.fill((byte) 0);
            b.set(ValueLayout.JAVA_INT, 0, 80);
            if ((int) this.hGetProcessMemoryInfo.invoke(this.hProcess, b, 80) == 0) return -1;
            return b.get(ValueLayout.JAVA_LONG, 16) / 1048576.0;
        }
        catch (Throwable t) {
            return -1;
        }
    }

    /** [可用物理内存, 可用页面文件]（MB）。MEMORYSTATUSEX 偏移 16 / 32 */
    private synchronized double[] readMemStatusMB() {
        try {
            MemorySegment b = this.memStatusBuf;
            if (b == null) return null;
            b.fill((byte) 0);
            b.set(ValueLayout.JAVA_INT, 0, 64);
            if ((int) this.hGlobalMemoryStatus.invoke(b) == 0) return null;
            return new double[]{
                b.get(ValueLayout.JAVA_LONG, 16) / 1048576.0,
                b.get(ValueLayout.JAVA_LONG, 32) / 1048576.0
            };
        }
        catch (Throwable t) {
            return null;
        }
    }

    private double readAvailableMB() {
        double[] ms = readMemStatusMB();
        return ms == null ? -1 : ms[0];
    }

    // ---------------------------------------------------------------- 输出

    private static String fmt(double mb) {
        if (mb < 0) return "?";
        return String.format(Locale.ROOT, "%.0f MB", mb);
    }

    private static void log(String s) {
        try {
            System.out.println("[sanr 内存] " + s);
        }
        catch (Throwable ignored) {
        }
    }

    /**
     * ★ 清理都跑在 WORKER 线程，而 {@code sendSystemMessage} 会碰客户端世界状态
     * （不是线程安全的）。这里统一丢回主线程执行；本来就在主线程时
     * {@code Minecraft.execute} 会同步直接跑，不会有延迟。
     */
    private static void chat(String s) {
        try {
            Minecraft mc = Minecraft.getInstance();
            mc.execute(() -> {
                try {
                    if (mc.player != null) mc.player.sendSystemMessage(Component.literal(s));
                }
                catch (Throwable ignored) {
                }
            });
        }
        catch (Throwable ignored) {
        }
    }
}
