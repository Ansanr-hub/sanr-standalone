package com.xiaohe66.sanr.mixin;

import com.xiaohe66.sanr.mods.AfkHost;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 游戏关闭前还原挂机模式改过的画面设置。
 *
 * <p>挂机模式把模拟距离/渲染距离/帧率写进了 {@code Options}，如果直接点 X 关游戏，
 * 这些值会随 options.txt 落盘 —— 下次启动玩家会发现设置被改小了。
 * 这里在 {@code Minecraft.close()} 的 HEAD 先还原，让随后任何保存拿到的都是原值。
 */
@Mixin(value = Minecraft.class, remap = false)
public class AfkRestoreMixin {

    @Inject(method = "close", at = @At("HEAD"), require = 0)
    private void sanr$restoreOnClose(CallbackInfo ci) {
        try {
            AfkHost.restoreOnExit();
        }
        catch (Throwable ignored) {
        }
    }
}
