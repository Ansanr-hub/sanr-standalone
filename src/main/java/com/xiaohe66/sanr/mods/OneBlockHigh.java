package com.xiaohe66.sanr.mods;

import com.xiaohe66.sanr.Module;
import com.xiaohe66.sanr.Setting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * 一格高：一直保持 1 格高（碰撞箱 0.6），原地就能钻进 1 格高的缝隙。
 *
 * <p>两种方式：鞘翅滑翔（能往前推）/ 爬行姿态（平地能走）。
 * 原版每刻都会重算姿态，所以「一直保持」必须每刻重新施加。
 */
public class OneBlockHigh extends Module {

    private final Setting.Bool useElytra = add(new Setting.Bool(
        "elytra", "用鞘翅滑翔",
        "开：强制滑翔姿态（0.6 高）并按视线方向前推；关：爬行姿态，平地能走。", true));

    private final Setting.Bool keep = add(new Setting.Bool(
        "keep", "一直保持一格高",
        "每刻重新施加，头顶没方块也不会站起来。", true));

    private final Setting.Num speed = add(new Setting.Num(
        "speed", "推进速度", "每刻沿视线推多少格，0.3~0.5 最稳。", 0.35, 0.05, 1.5, false));

    private final Setting.Num ticks = add(new Setting.Num(
        "ticks", "推进刻数", "推多少刻后停（20 刻 = 1 秒），0 = 只保持滑翔。", 10, 0, 60, true));

    private int timer = 0;
    private int retry = 0;

    public OneBlockHigh() {
        super("one-block-high", "一格高", "一直保持 1 格高，原地钻进 1 格高的缝隙。");
    }

    @Override
    public void onEnable() {
        this.timer = 0;
        this.retry = 0;
        apply();
    }

    private Minecraft mc() {
        return Minecraft.getInstance();
    }

    private net.minecraft.world.entity.player.Player pl() {
        return mc().player;
    }

    private boolean hasElytra() {
        var p = pl();
        if (p == null) return false;
        try {
            return p.getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA);
        }
        catch (Throwable t) {
            return false;
        }
    }

    private void apply() {
        var p = pl();
        if (p == null) return;
        if (this.useElytra.value && hasElytra()) {
            forceGlide();
            return;
        }
        p.setPose(Pose.SWIMMING);
        p.setSwimming(true);
    }

    /** 本地置滑翔标志 + 补 START_FALL_FLYING 包，否则服务端还按 1.8 格算 */
    private void forceGlide() {
        try {
            var p = pl();
            if (p == null || p.isFallFlying()) return;
            p.startFallFlying();
            var conn = mc().getConnection();
            if (conn != null) {
                conn.send(new ServerboundPlayerCommandPacket(
                    p, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
            }
        }
        catch (Throwable ignored) {
        }
    }

    @Override
    public void onTick() {
        var p = pl();
        if (p == null || mc().level == null) return;

        if (this.keep.value) apply();

        if (!this.useElytra.value) return;

        if (!p.isFallFlying() && this.retry++ % 5 == 0) forceGlide();

        int limit = (int) Math.round(this.ticks.value);
        this.timer++;
        if (limit <= 0 || this.timer > limit) return;

        Vec3 look = p.getLookAngle();
        double len = Math.sqrt(look.x * look.x + look.z * look.z);
        if (len < 1.0E-4) return;
        double sp = this.speed.value;
        p.setDeltaMovement(look.x / len * sp, 0.0, look.z / len * sp);
    }
}
