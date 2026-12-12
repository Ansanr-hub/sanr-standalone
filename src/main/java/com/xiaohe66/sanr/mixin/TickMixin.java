package com.xiaohe66.sanr.mixin;

import com.xiaohe66.sanr.Module;
import com.xiaohe66.sanr.Sanr;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 每刻驱动所有开启的模块。 */
@Mixin(value = Minecraft.class, remap = false)
public class TickMixin {

    @Inject(method = "tick", at = @At("TAIL"))
    private void sanr$tick(CallbackInfo ci) {
        Sanr.init();
        for (Module m : Sanr.MODULES) {
            if (!m.enabled) continue;
            try {
                m.onTick();
            }
            catch (Throwable ignored) {
            }
        }
    }
}
