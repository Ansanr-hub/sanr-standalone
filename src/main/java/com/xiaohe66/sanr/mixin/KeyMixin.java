package com.xiaohe66.sanr.mixin;

import com.xiaohe66.sanr.Sanr;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 模块快捷键：设置模块的键 = 打开本界面，其它模块的键 = 开关该模块。 */
@Mixin(value = KeyboardHandler.class, remap = false)
public class KeyMixin {

    @Inject(method = "keyPress", at = @At("HEAD"))
    private void sanr$key(long window, int action, KeyEvent event, CallbackInfo ci) {
        if (action != 1) return;                       // 只处理按下
        Minecraft mc = Minecraft.getInstance();

        // ★ 挂机停绘时画面冻结、看不到界面 —— 只认 ESC 唤醒（GLFW_KEY_ESCAPE = 256）。
        //   不绑"任意键"：那样按 W 想跑路也会先把渲染拉回来，反而打断挂机。
        if (event.key() == 256) {
            com.xiaohe66.sanr.mods.AfkHost.wakeUp();
        }

        if (mc.gui != null && mc.gui.screen() != null) return;   // 界面开着时不处理
        Sanr.init();

        for (com.xiaohe66.sanr.Module m : Sanr.MODULES) {
            int want = m.keybind;
            boolean openGui = m instanceof com.xiaohe66.sanr.mods.GuiConfig;
            if (openGui && want == 0) want = 344;      // 兜底：设置页的键空了也还能打开
            if (want == 0 || want != event.key()) continue;
            if (openGui) {
                mc.setScreenAndShow(new com.xiaohe66.sanr.gui.SanrScreen());
                return;
            }
            m.toggle();
            return;
        }
    }
}
