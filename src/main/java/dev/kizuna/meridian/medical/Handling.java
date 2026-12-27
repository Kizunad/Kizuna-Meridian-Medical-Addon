package dev.kizuna.meridian.medical;

import io.netty.buffer.ByteBuf;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentSyncPredicate;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * 一个人正在做的外治动作，同步给看得见的客户端：手里该画什么（药罐、膏药、拔出的箭……）由客户端照剪辑的时刻定。
 *
 * @param clip      放的哪段剪辑
 * @param clipTicks 剪辑原长
 * @param item      手里拿的那样东西：外治物的 id；敷眼药时是盖眼的那件
 * @param startTick 从哪个世界时刻放起
 * @param useTicks  这一趟实际放多久
 */
public record Handling(String clip, int clipTicks, String item, long startTick, int useTicks) {
    static final StreamCodec<ByteBuf, Handling> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, Handling::clip, ByteBufCodecs.VAR_INT, Handling::clipTicks,
            ByteBufCodecs.STRING_UTF8, Handling::item, ByteBufCodecs.VAR_LONG, Handling::startTick,
            ByteBufCodecs.VAR_INT, Handling::useTicks, Handling::new);
    public static final AttachmentType<Handling> TYPE = AttachmentRegistry.create(MedicalMod.id("handling"),
            builder -> builder.syncWith(STREAM_CODEC, AttachmentSyncPredicate.all()));

    /** 开服、开客户端时就登记：进服握手时客户端没报上的附着数据，服务器不会同步给它。 */
    static void register() {
        // 载入本类时已登记。
    }

    /** 此刻放到剪辑的第几刻；读条比剪辑短时按原速，和播放倍率同一算法。 */
    public float clipTick(double now) {
        return (float) ((now - startTick) * Math.min(1, (double) clipTicks / useTicks));
    }
}
