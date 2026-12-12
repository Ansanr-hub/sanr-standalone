package com.xiaohe66.sanr.mods;

import com.xiaohe66.sanr.Module;
import com.xiaohe66.sanr.Setting;

/** 设置：窗口宽高、背景模糊强度、压暗程度，以及打开本界面的快捷键。 */
public class GuiConfig extends Module {

    public final Setting.Num width = add(new Setting.Num(
        "width", "窗口宽度", "界面窗口宽度（像素）。", 362, 300, 900, true));

    public final Setting.Num height = add(new Setting.Num(
        "height", "窗口高度", "界面窗口高度（像素）。", 224, 180, 620, true));

    public final Setting.Num blur = add(new Setting.Num(
        "blur", "背景模糊", "模糊强度，0 = 不模糊（实际半径 = 该值 × 4，上限 10）。\n"
            + "走游戏自带的菜单模糊通道，只在本界面打开时生效。", 0.8842, 0, 4, false));

    public final Setting.Num darken = add(new Setting.Num(
        "darken", "背景压暗", "模糊层上再压一层黑的强度，0 = 不压。", 0.4989, 0, 0.6, false));

    public GuiConfig() {
        super("gui", "设置", "窗口尺寸与背景模糊；这里的按键绑定是**打开本界面**的快捷键。");
        this.keybind = 344;      // 默认右 Shift
    }
}
