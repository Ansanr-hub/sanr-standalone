package com.xiaohe66.sanr.mixin;

import com.xiaohe66.sanr.Module;
import com.xiaohe66.sanr.Sanr;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.GuiRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 背景模糊：在 GUI 渲染的最开头跑一次 blur。
 *
 * <p>26.2 的模糊一帧只允许跑一次（第二次抛
 * {@code IllegalStateException: Can only blur once per frame}），
 * 所以**不能**在 Screen 里再调 extractBlurredBackground。
 * 这里在 {@code GuiRenderer.render()} 的 HEAD 执行，此时帧缓冲里只有世界，
 * 物品栏和 HUD 都还没画 —— 背景糊、前景清晰。
 *
 * <p>用 nanoTime 做 1ms 去重，防止同一帧被多次调用。
 */
@Mixin(value = GuiRenderer.class, remap = false)
public class BlurOnceMixin {

    private static long lastNs = 0L;

    @Inject(method = "render", at = @At("HEAD"))
    private void sanr$blur(CallbackInfo ci) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.gui == null) return;
            if (!(mc.gui.screen() instanceof com.xiaohe66.sanr.gui.SanrScreen)) return;

            double k = 1.6;
            for (Module m : Sanr.MODULES) {
                if (m instanceof com.xiaohe66.sanr.mods.GuiConfig g) {
                    k = g.blur.value;
                    break;
                }
            }
            if (k <= 0) return;

            long now = System.nanoTime();
            if (now - lastNs < 1_000_000L) return;      // 1ms 内不重复
            lastNs = now;
            mc.gameRenderer.processBlurEffect();
        }
        catch (Throwable ignored) {
        }
    }
}
