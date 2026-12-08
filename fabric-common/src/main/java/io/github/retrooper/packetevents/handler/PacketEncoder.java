/*
 * FIXED VERSION: Restored buffer management logic
 */

package io.github.retrooper.packetevents.handler;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.event.ProtocolPacketEvent;
import com.github.retrooper.packetevents.exception.CancelPacketException;
import com.github.retrooper.packetevents.exception.InvalidDisconnectPacketSend;
import com.github.retrooper.packetevents.exception.PacketProcessException;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.PacketSide;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.ExceptionUtil;
import com.github.retrooper.packetevents.util.PacketEventsImplHelper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDisconnect;
import io.github.retrooper.packetevents.factory.fabric.FabricPacketEventsAPI;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import org.jetbrains.annotations.ApiStatus;

@ApiStatus.Internal @ChannelHandler.Sharable
public class PacketEncoder extends ChannelOutboundHandlerAdapter {

    private static final boolean NETTY_4_1_0;

    static {
        boolean netty410 = false;
        try {
            ChannelPromise.class.getDeclaredMethod("unvoid");
            netty410 = true;
        } catch (NoSuchMethodException ignored) {
        }
        NETTY_4_1_0 = netty410;
    }

    private final PacketSide side;
    public User user;
    // Mapping-typed player: yarn ServerPlayerEntity on intermediary. ServerPlayer on official
    //  Concrete-only handling is delegated to AbstractFabricPlayerManager.
    public Object player;
    private final boolean preViaVersion;

    public PacketEncoder(PacketSide side, User user, boolean preViaVersion) {
        this.side = side;
        this.user = user;
        this.preViaVersion = preViaVersion;
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
        if (!(msg instanceof ByteBuf in) || !in.isReadable()) {
            ctx.write(msg, promise);
            return;
        }

        if (NETTY_4_1_0) {
            promise = promise.unvoid();
        } else if (promise == ctx.voidPromise()) {
            promise = ctx.newPromise();
        }
        try {
            handlePacket(ctx, in, promise, !preViaVersion);
            if (in.isReadable() && !preViaVersion && PacketEvents.getAPI().getSettings().isPreViaInjection()
                    && ctx.pipeline().get("pre-" + PacketEvents.ENCODER_NAME) == null) {
                handlePacket(ctx, in, promise, false);
            }
        } catch (Throwable throwable) {
            in.release();
            throw throwable;
        }

        if (in.isReadable()) {
            ctx.write(in, promise);
        } else {
            in.release();
            promise.trySuccess();
        }
    }

    private void handlePacket(ChannelHandlerContext ctx, ByteBuf buffer, ChannelPromise promise,
                              boolean autoProtocolTranslation) throws Exception {
        ProtocolPacketEvent protocolPacketEvent = PacketEventsImplHelper.handlePacket(
                ctx.channel(), this.user, this.player, buffer, autoProtocolTranslation, this.side
        );

        if (protocolPacketEvent instanceof PacketSendEvent packetSendEvent && packetSendEvent.hasTasksAfterSend()) {
            promise.addListener((p) -> {
                for (Runnable task : packetSendEvent.getTasksAfterSend()) {
                    task.run();
                }
            });
        }
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
        if (ExceptionUtil.isException(cause, CancelPacketException.class)) return;
        if (ExceptionUtil.isException(cause, InvalidDisconnectPacketSend.class)) return;

        boolean didWeCauseThis = ExceptionUtil.isException(cause, PacketProcessException.class);
        if (didWeCauseThis && (user == null || user.getEncoderState() != ConnectionState.HANDSHAKING)) {
            if (PacketEvents.getAPI().getSettings().isKickOnPacketExceptionEnabled()) {
                try {
                    if (user != null && player != null) {
                        WrapperPlayServerDisconnect disconnectPacket = new WrapperPlayServerDisconnect(
                                net.kyori.adventure.text.Component.text("Invalid packet")
                        );
                        user.sendPacket(disconnectPacket);
                    }
                } catch (Exception ignored) {}
                ctx.channel().close();
                if (player != null) {
                    FabricPacketEventsAPI.getServerAPI().getPlayerManager()
                            .kickOnException(player, "Invalid packet");
                }
            }
        }
        super.exceptionCaught(ctx, cause);
    }
}