package com.xiaohe66.sanr;

import java.util.ArrayList;
import java.util.List;

/** 模块基类：名字、描述、开关、设置项、tick / HUD 回调。 */
public abstract class Module {

    public final String id;
    public final String name;
    public final String desc;
    public final List<Setting<?>> settings = new ArrayList<>();

    /** 开关状态（GUI 里直接改它 + 调 onEnable/onDisable） */
    public boolean enabled = false;

    /** 快捷键（GLFW 键码，0 = 未绑定） */
    public int keybind = 0;

    protected Module(String id, String name, String desc) {
        this.id = id;
        this.name = name;
        this.desc = desc;
    }

    protected <T extends Setting<?>> T add(T s) {
        this.settings.add(s);
        return s;
    }

    public void toggle() {
        this.enabled = !this.enabled;
        if (this.enabled) onEnable();
        else onDisable();
        Sanr.save();
    }

    /** 全部设置恢复默认（不动开关和快捷键） */
    public void resetSettings() {
        for (Setting<?> s : this.settings) {
            if (s instanceof Setting.Bool b) b.value = b.defaultValue;
            else if (s instanceof Setting.Num n) n.value = n.defaultValue;
            else if (s instanceof Setting.Choice c) c.value = c.defaultValue;
            // Button / ReadOnly 没有可重置的状态
        }
        Sanr.save();
    }

    public void onEnable() {
    }

    public void onDisable() {
    }

    /** 每刻调用（只在 enabled 时） */
    public void onTick() {
    }

    /** 每帧 HUD 绘制（只在 enabled 时） */
    public void onHud(net.minecraft.client.gui.GuiGraphicsExtractor g,
                      net.minecraft.client.gui.Font font) {
    }
}
