package com.xiaohe66.sanr.mixin;

import com.xiaohe66.sanr.Module;
import com.xiaohe66.sanr.Sanr;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** HUD 绘制钩子：26.2 的 HUD 主体在 Hud.extractRenderState 里。 */
@Mixin(value = Hud.class, remap = false)
public class HudMixin {

    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void sanr$hud(GuiGraphicsExtractor g, DeltaTracker delta, CallbackInfo ci) {
        Sanr.init();
        var mc = net.minecraft.client.Minecraft.getInstance();
        for (Module m : Sanr.MODULES) {
            if (!m.enabled) continue;
            try {
                m.onHud(g, mc.font);
            }
            catch (Throwable ignored) {
            }
        }
    }
}
