package com.xiaohe66.sanr.mixin;

import com.xiaohe66.sanr.mods.AfkHost;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 挂机模式：完全停绘。
 *
 * <p>{@code GameRenderer.render(DeltaTracker, boolean)} 是 26.2 每帧的主渲染入口，
 * HEAD cancel 掉就是「这一帧什么都不画」——客户端渲染线程基本空转，
 * 画面停在最后一帧（看起来像卡死），但服务端 tick 照常跑、局域网连接不断。
 *
 * <p>唤醒：按任意键（见 KeyMixin）或关掉模块。
 */
@Mixin(value = GameRenderer.class, remap = false)
public class AfkRenderMixin {

    @Inject(method = "render", at = @At("HEAD"), cancellable = true, require = 0)
    private void sanr$suspendRender(DeltaTracker delta, boolean tick, CallbackInfo ci) {
        if (AfkHost.renderSuspended()) {
            ci.cancel();
        }
    }
}
