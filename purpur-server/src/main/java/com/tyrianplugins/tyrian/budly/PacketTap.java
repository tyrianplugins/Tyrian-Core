package com.tyrianplugins.tyrian.budly;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundSwingPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;

/** Reads along on the network thread and groups what the player sent by ticks of the player's game. Never changes a packet. */
final class PacketTap extends ChannelDuplexHandler {

    /** Everything from one tick of the player's game. */
    static final class Frame {
        long time;
        boolean moved;
        double x;
        double y;
        double z;
        boolean turned;
        float yaw;
        float pitch;
        boolean ground;
        boolean teleported;
        int swings;
        /** The hand also moves for digging, placing and throwing, which are no clicks. */
        boolean busy;
        /** False for old versions of the game, which do not tell where a tick ends. */
        boolean exact;
        final List<Integer> attacks = new ArrayList<>(1);
    }

    private static final int MAX_WAITING = 2000;
    private static final int DIGGING_PAUSE = 10;

    final ConcurrentLinkedQueue<Frame> frames = new ConcurrentLinkedQueue<>();
    private final AtomicInteger waiting = new AtomicInteger();
    volatile boolean pushed;
    private Frame current = new Frame();
    private boolean digging;
    private int diggingPause;
    private boolean exact;
    private int movesWithoutEnd;

    @Override
    public void channelRead(final ChannelHandlerContext context, final Object message) throws Exception {
        try {
            this.read(message);
        } finally {
            super.channelRead(context, message);
        }
    }

    @Override
    public void write(final ChannelHandlerContext context, final Object message, final ChannelPromise promise) throws Exception {
        if (message instanceof ClientboundExplodePacket) {
            this.pushed = true;
        }
        super.write(context, message, promise);
    }

    private void read(final Object message) {
        switch (message) {
            case final ServerboundClientTickEndPacket end -> {
                this.exact = true;
                this.movesWithoutEnd = 0;
                this.close();
            }
            case final ServerboundMovePlayerPacket move -> {
                final Frame frame = this.current;
                if (move.hasPosition()) {
                    frame.moved = true;
                    frame.x = move.getX(0);
                    frame.y = move.getY(0);
                    frame.z = move.getZ(0);
                }
                if (move.hasRotation()) {
                    frame.turned = true;
                    frame.yaw = move.getYRot(0);
                    frame.pitch = move.getXRot(0);
                }
                frame.ground = move.isOnGround();
                if (++this.movesWithoutEnd > 40) {
                    this.exact = false;
                    this.close();
                }
            }
            case final ServerboundSwingPacket swing -> this.current.swings++;
            case final ServerboundInteractPacket interact -> {
                if (interact.isAttack()) {
                    this.current.attacks.add(interact.getEntityId());
                } else {
                    this.current.busy = true;
                }
            }
            case final ServerboundPlayerActionPacket action -> {
                this.current.busy = true;
                switch (action.getAction()) {
                    case START_DESTROY_BLOCK -> this.digging = true;
                    case STOP_DESTROY_BLOCK, ABORT_DESTROY_BLOCK -> {
                        this.digging = false;
                        this.diggingPause = DIGGING_PAUSE;
                    }
                    default -> {
                    }
                }
            }
            case final ServerboundUseItemOnPacket use -> this.current.busy = true;
            case final ServerboundUseItemPacket use -> this.current.busy = true;
            case final ServerboundAcceptTeleportationPacket accept -> this.current.teleported = true;
            default -> {
            }
        }
    }

    private void close() {
        final Frame frame = this.current;
        this.current = new Frame();
        frame.time = System.nanoTime();
        frame.exact = this.exact;
        frame.busy |= this.digging || this.diggingPause > 0;
        if (this.diggingPause > 0) {
            this.diggingPause--;
        }
        if (this.waiting.get() < MAX_WAITING) { // the server hangs, or somebody floods it
            this.waiting.incrementAndGet();
            this.frames.add(frame);
        }
    }

    Frame poll() {
        final Frame frame = this.frames.poll();
        if (frame != null) {
            this.waiting.decrementAndGet();
        }
        return frame;
    }
}
