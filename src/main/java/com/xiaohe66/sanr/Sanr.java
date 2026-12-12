package com.xiaohe66.sanr;

import java.util.ArrayList;
import java.util.List;

/**
 * 独立版内核：模块注册表 + 配置读写。
 *
 * <p>不依赖任何客户端模组（慧星 / malilib 等），只用 Minecraft 自带的 API。
 * 文件格式刻意用 Properties（key=value），避免额外依赖 Gson。
 */
public final class Sanr {

    public static final String MOD_ID = "sanr-standalone";
    public static final String VERSION = "0.3.3";

    /** 全部模块（顺序 = GUI 里的显示顺序） */
    public static final List<Module> MODULES = new ArrayList<>();

    private static boolean inited = false;

    private Sanr() {
    }

    /** 由 mixin 第一次进游戏时调用（幂等） */
    public static void init() {
        if (inited) return;
        inited = true;

        // 初始化在渲染/刻循环里被调用，任何异常都不能冒出去（否则每帧崩一次）
        try {
            // 设置放最上面（它是入口页）
            MODULES.add(new com.xiaohe66.sanr.mods.GuiConfig());
            MODULES.add(new com.xiaohe66.sanr.mods.MemoryOptimizer());
            MODULES.add(new com.xiaohe66.sanr.mods.OneBlockHigh());
            MODULES.add(new com.xiaohe66.sanr.mods.AfkHost());

            load();
        }
        catch (Throwable t) {
            System.out.println("[sanr] 初始化失败: " + t);
        }
    }

    // ---------------- 配置 ----------------

    private static java.io.File configFile() {
        return new java.io.File("config/sanr-standalone.properties");
    }

    public static void load() {
        java.util.Properties p = new java.util.Properties();
        java.io.File f = configFile();
        if (!f.isFile()) return;
        try (java.io.FileReader r = new java.io.FileReader(f, java.nio.charset.StandardCharsets.UTF_8)) {
            p.load(r);
        }
        catch (Throwable ignored) {
            return;
        }
        for (Module m : MODULES) {
            String en = p.getProperty(m.id + ".enabled");
            if (en != null) m.enabled = Boolean.parseBoolean(en);
            String kb = p.getProperty(m.id + ".keybind");
            if (kb != null) {
                try { m.keybind = Integer.parseInt(kb); } catch (Throwable ignored) { }
            }
            for (Setting<?> s : m.settings) {
                String v = p.getProperty(m.id + "." + s.id);
                if (v != null) s.fromString(v);
            }
        }
    }

    public static void save() {
        // 模块还没注册就写盘的话会把整个配置文件清空（Properties 空表 = 0 字节内容）
        if (MODULES.isEmpty()) return;
        java.util.Properties p = new java.util.Properties();
        for (Module m : MODULES) {
            p.setProperty(m.id + ".enabled", Boolean.toString(m.enabled));
            p.setProperty(m.id + ".keybind", Integer.toString(m.keybind));
            for (Setting<?> s : m.settings) {
                p.setProperty(m.id + "." + s.id, s.asString());
            }
        }
        java.io.File f = configFile();
        java.io.File dir = f.getParentFile();
        if (dir != null && !dir.isDirectory()) dir.mkdirs();
        try (java.io.FileWriter w = new java.io.FileWriter(f, java.nio.charset.StandardCharsets.UTF_8)) {
            p.store(w, "sanr standalone config");
        }
        catch (Throwable ignored) {
        }
    }
}
