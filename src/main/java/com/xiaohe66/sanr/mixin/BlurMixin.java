package com.xiaohe66.sanr.mixin;

import com.xiaohe66.sanr.Module;
import com.xiaohe66.sanr.Sanr;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlobalSettingsUniform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * 背景模糊强度：把自己的界面打开时，把菜单模糊半径乘以设置里的倍数。
 *
 * <p>26.2 里模糊半径来自 {@code Options.menuBackgroundBlurriness}，每帧传给
 * {@code GlobalSettingsUniform.update(..., int menuBlurRadius, ...)}（第 6 个参数，
 * 实例方法局部变量表 index=8）。这里只改入参，不动玩家的游戏设置。
 */
@Mixin(value = GlobalSettingsUniform.class, remap = false)
public class BlurMixin {

    @ModifyVariable(method = "update", at = @At("HEAD"), argsOnly = true,
        index = 8, require = 0)
    private int sanr$scaleBlur(int radius) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.gui == null) return radius;
            if (!(mc.gui.screen() instanceof com.xiaohe66.sanr.gui.SanrScreen)) return radius;

            double k = 1.0;
            for (Module m : Sanr.MODULES) {
                if (!(m instanceof com.xiaohe66.sanr.mods.GuiConfig g)) continue;
                k = g.blur.value;
                break;
            }
            if (k <= 0.0) return 0;
            // ★ 统一算成「绝对半径 = 设置值 × 4」，与 SanrScreen.added() 写进
            // Options.menuBackgroundBlurriness 的值完全一致。
            // 以前是 radius * k，而 radius 本身已经是 k*4 —— 等于乘了两次，
            // 默认 1.6 会被放大到上限 10，滑块到 2.5 就早早顶格。
            int out = (int) Math.round(k * 4.0);
            return Math.max(1, Math.min(10, out));
        }
        catch (Throwable ignored) {
            return radius;
        }
    }
}
