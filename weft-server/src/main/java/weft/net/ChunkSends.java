package weft.net;

import ca.spottedleaf.moonrise.patches.chunk_system.player.RegionizedPlayerChunkLoader.PlayerChunkLoaderData;
import io.papermc.paper.antixray.ChunkPacketBlockController;
import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import org.bukkit.event.HandlerList;
import weft.Picture;
import weft.Switch;
import weft.Verify;
import weft.area.Area;
import weft.area.Areas;
import weft.area.Beside;
import weft.area.Cause;
import weft.area.Crew;
import weft.area.Here;
import weft.area.Watcher;
import weft.area.Work;
import weft.state.Shared;
import weft.state.TurnState;

/**
 * The chunks that the players of a level get in this tick, made by several threads. Paper goes through the players once: what somebody still has to load, and then what he can get.
 * Here the main thread does the first part for all of them, and then one thread sends to one player each. That part reads the chunks and writes only what belongs to the player;
 * what the rest of the server hears of it follows on the main thread, in the order of the players. The packets go out in that order as well ({@link TapeStrips}).
 *
 * <p>While somebody loads chunks, listeners can run. Before one does, all who were before him get their chunks ({@link #beforeForeignCode}), as in Paper. With listeners for a chunk
 * that a player gets, or with something that hides ores, the main thread does everything itself.</p>
 *
 * <p><b>In a crowded area</b> ({@code crowd.sends}) the main thread does not wait for them. It goes through the players once, as Paper does, and where that sends a chunk it only notes who gets which one
 * ({@link #put}); the others make the packets while it goes on with the players and then with the random ticks and the spawning, see {@link Crowd}.</p>
 */
public final class ChunkSends extends Work {

    private static final Switch SWITCH = Switch.of("team.chunks", true);
    /** For fewer chunks in a tick the other threads are not worth waking. */
    private static final int LEAST = Integer.getInteger("weft.team.leastChunks", 6);

    // main thread
    private static final ArrayList<PlayerChunkLoaderData> WAITING = new ArrayList<>();
    @Nullable
    private static Area current; // null if everybody gets his chunks at once
    private static int before; // how many there were in the last tick with any
    private static boolean held;
    /** Off: the main thread waits until the packets of all chunks are made. */
    private static final Switch CROWD = Switch.of("crowd.sends", true);
    @Nullable
    private static Crowd crowd; // from the first player to the last packet
    // for the log
    private static long crowds;
    private static long notes;
    private static long early; // packets had to go out before the chunk loop was over
    private static long changed; // a chunk was about to be changed before its packets were there
    private static long passes;
    private static long chunks;
    private static long alone;
    private static long single; // passes that were not worth it
    private static long few;

    private static int lastPass;

    private final int pass = ++lastPass == 0 ? ++lastPass : lastPass; // 0 means never, see ChunkShare.Entry
    private final Area area;
    private final PlayerChunkLoaderData[] players;
    private final int threads;
    private final AtomicInteger next = new AtomicInteger();
    private final AtomicInteger inside = new AtomicInteger();
    private volatile boolean closed;
    @Nullable
    private volatile Throwable failure;

    private ChunkSends(final Area area, final PlayerChunkLoaderData[] players, final int threads) {
        this.area = area;
        this.players = players;
        this.threads = threads;
    }

    /** Whether the other threads work beside the main thread from the chunk loader on, in a crowded area. */
    public static boolean areBeside() {
        return SWITCH.on() && CROWD.on();
    }

    // ---- main thread, from RegionizedPlayerChunkLoader

    /** Before the loop over the players. */
    public static void begin(final Area area, final int players) {
        WAITING.clear();
        current = null;
        if (crowd != null) { // after a failure
            crowd.end();
            crowd = null;
        }
        if (!SWITCH.on() || !weft.team.Team.isUsed() || Crew.parallelism() == 1 || Crew.isBusy() || !Crew.isOwner() || !Tape.SWITCH.on() || !ChunkShare.SWITCH.on()
            || area.ownsLists() && !(area.crowded && area.route.sharesFront()) || area.level.chunkPacketBlockController != ChunkPacketBlockController.NO_OPERATION_INSTANCE || hasListeners(PlayerChunkLoadEvent.getHandlerList())) {
            return;
        }
        final boolean likely = before >= LEAST && players > 1; // there were some in the last tick, so most likely there are some again
        final boolean awake = Crew.isHolding();
        if (CROWD.on() && area.crowded && area.watch == null && (awake || likely)) {
            crowd = new Crowd(area, before);
            if (Crew.beside(crowd)) {
                crowd.watch();
            } else {
                crowd = null;
            }
        }
        if (crowd == null) {
            current = area;
        }
        if (likely && !awake) {
            held = true;
            Crew.hold(Crew.teamSize() - 1);
        }
    }

    /** Whether the packets are made beside the main thread from now on, see {@link #put}. */
    public static boolean isBeside() {
        return crowd != null;
    }

    /** Whether the player gets his chunks later, see {@link PlayerChunkLoaderData#weft$sendBeside}. */
    public static boolean add(final PlayerChunkLoaderData player) {
        return current != null && WAITING.add(player);
    }

    /**
     * Instead of {@code PlayerChunkSender.sendChunk}: another thread makes the packet, and the player gets it before anything else that is sent to him from now on.
     *
     * @return false if the caller has to do it
     */
    public static boolean put(final ServerGamePacketListenerImpl player, final ServerLevel level, final LevelChunk chunk) {
        final Crowd crowd = ChunkSends.crowd;
        if (crowd == null || !Crew.isOwner() || crowd.area().level != level) {
            return false;
        }
        crowd.put(player, level, chunk);
        return true;
    }

    /** Whether this one hears of the area because of the chunks for its players, and lets the tracker do so as well. */
    static boolean isWatcher(final Watcher watcher) {
        return watcher == crowd;
    }

    /** Before the main thread sends something to several players: whoever still waits for chunks gets them first. */
    static void beforeTape() {
        final Crowd crowd = ChunkSends.crowd;
        if (crowd != null && Crew.isOwner() && crowd.hasUnsent()) {
            ++early;
            crowd.flush();
        }
    }

    /** The same for one of them. */
    static void before(final Connection player) {
        final Crowd crowd = ChunkSends.crowd;
        if (crowd != null && player.weft$waitsFor == crowd.id && Crew.isOwner() && crowd.hasUnsent()) {
            ++early;
            crowd.flush();
        }
    }

    /** Verify mode, whenever the main thread sends something: nobody who gets it still waits for a chunk that was put down for him before. */
    public static void verifyOrder(final Connection player) {
        if (Crew.isOwner()) {
            Verify.check("crowd.order.one", crowd == null || !TapeStrip.waits || player.weft$waitsFor != crowd.id, () -> "a chunk is late");
        }
    }

    /** From the {@link Watcher} of the area. If something of a chunk is about to be written, or a block entity is asked for, its packets are made of what is there now. */
    static void outside(final Here here, final Cause cause, @Nullable final BlockPos pos) {
        final Crowd crowd = ChunkSends.crowd;
        if (crowd != null && (cause == Cause.BLOCK_WRITE || cause == Cause.BLOCK_ENTITY) && !here.ofAreaThread) {
            crowd.changes(pos);
        }
    }

    /** All packets are made and sent, and the threads are done with that. Before the changed blocks and the tracker of the area are sent. */
    public static void over() {
        final Crowd crowd = ChunkSends.crowd;
        if (crowd != null) {
            try {
                crowd.flush();
            } finally {
                ChunkSends.crowd = null;
                if (held) {
                    held = false;
                    Crew.release();
                }
                crowd.end();
            }
        }
    }

    /**
     * The server goes down, maybe in the middle of a tick that has failed. Whatever has thrown would throw again for the next listener and for every player who leaves, and the worlds would not be saved. What
     * is not sent yet stays here.
     */
    public static void stop() {
        if (!Crew.isOwner()) { // the watchdog: the server thread hangs somewhere, and nothing of this is asked by another one
            return;
        }
        final Crowd crowd = ChunkSends.crowd;
        ChunkSends.crowd = null;
        current = null;
        WAITING.clear();
        TapeStrip.waits = false;
        held = false; // the threads end anyway
        if (crowd != null) {
            crowd.end();
        }
        ChangedBlocks.stop();
        TrackerPass.stop();
        TapeStrips.stop();
    }

    /** Before code runs that nobody knows: those who were before get their chunks first. */
    public static void beforeForeignCode() {
        if (crowd != null) {
            beforeTape();
        }
        if (current != null && !WAITING.isEmpty() && Crew.isOwner()) {
            send();
        }
    }

    /** After the loop. */
    public static void end() {
        if (crowd != null) {
            before = crowd.noMore();
            return;
        }
        if (current == null) {
            return;
        }
        try {
            before = 0;
            send();
        } finally {
            current = null;
            if (held) {
                held = false;
                Crew.release();
            }
        }
    }

    private static void send() {
        if (WAITING.isEmpty()) {
            return;
        }
        final PlayerChunkLoaderData[] players = WAITING.toArray(PlayerChunkLoaderData[]::new);
        WAITING.clear();
        int count = 0;
        for (final PlayerChunkLoaderData player : players) {
            count += player.weft$sendsLeft();
        }
        before += count;
        final int threads = Crew.teamSize();
        if (players.length == 1) {
            ++single;
        } else if (count < LEAST) {
            ++few;
        }
        if (players.length > 1 && count >= LEAST && TapeStrips.open(current.level, threads, players.length)) {
            ++passes;
            final ChunkSends pass = new ChunkSends(current, players, threads);
            try {
                Crew.publish(pass, players.length - 1);
                pass.join();
            } finally {
                TapeStrips.close();
            }
        }
        for (final PlayerChunkLoaderData player : players) {
            chunks += player.weft$sentBeside();
            alone += player.weft$endSends();
        }
    }

    private static boolean hasListeners(final HandlerList handlers) {
        return handlers.getRegisteredListeners().length != 0;
    }

    private void join() {
        try {
            this.take(0);
        } finally {
            this.closed = true;
            final long start = Picture.start();
            while (this.inside.get() != 0) {
                Thread.onSpinWait();
            }
            Picture.end(Picture.Piece.LAST, 2, start);
            Crew.withdraw();
        }
        if (this.failure != null) {
            throw ChunkSends.<RuntimeException>unchecked(this.failure);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> T unchecked(final Throwable thrown) throws T {
        throw (T)thrown;
    }

    /** For the log. */
    public static String report() {
        return "chunks for players: " + passes + " passes with " + chunks + ", " + alone + " by the main thread alone; not worth it: one player " + single + ", few chunks " + few
            + "; of crowds " + crowds + " passes with " + notes + ", sent before the end " + early + ", chunk about to change " + changed;
    }

    /**
     * The chunks for the players of a crowded area, a packet a piece. The first thread that needs a chunk compares it with what is known of it ({@link ChunkShare.Entry}), and until that is done the others
     * take packets of other chunks.
     *
     * <p>What the packets read does not change under them: before the main thread writes a block of a chunk or asks for a block entity, it waits for the packets of that chunk ({@link #changes}). They go
     * out in the order of the notes before the main thread sends anything else to a player who waits for one, before code of a plugin runs, and at the latest before the changed blocks.</p>
     */
    private static final class Crowd extends Beside implements Watcher {

        private final int id = nextPass();
        private int pass = this.id;

        /** One packet. */
        private final class Note extends Piece {

            private final ServerGamePacketListenerImpl player;
            private final ServerLevel level;
            private final LevelChunk chunk;
            /** Null if nobody else needs this chunk. */
            @Nullable
            private final ChunkShare.Entry entry;
            private final int pass;
            @Nullable
            private ClientboundLevelChunkWithLightPacket packet;

            private Note(final ServerGamePacketListenerImpl player, final ServerLevel level, final LevelChunk chunk, @Nullable final ChunkShare.Entry entry, final int pass) {
                this.player = player;
                this.level = level;
                this.chunk = chunk;
                this.entry = entry;
                this.pass = pass;
            }

            @Override
            protected boolean waits() {
                if (this.entry == null) {
                    return false;
                }
                this.entry.prepare(this.level, this.chunk, this.pass);
                return !this.entry.isReady(this.pass);
            }

            @Override
            protected void run(final int slot) {
                if (this.entry == null) {
                    this.packet = new ClientboundLevelChunkWithLightPacket(this.chunk, this.level.getLightEngine(), null, null, false);
                    return;
                }
                this.entry.prepare(this.level, this.chunk, this.pass);
                if (this.entry.await(this.pass, () -> Crowd.this.hasFailed())) {
                    this.packet = this.entry.packet(this.level, this.chunk);
                }
            }
        }

        private Crowd(final Area area, final int expected) {
            super(area, expected + (expected >> 1));
        }

        private static int nextPass() {
            return ++lastPass == 0 ? ++lastPass : lastPass;
        }

        private Area area() {
            return this.area;
        }

        private void put(final ServerGamePacketListenerImpl player, final ServerLevel level, final LevelChunk chunk) {
            final ChunkShare.Entry entry = ChunkShare.mayShare(level, player) ? chunk.weft$area.current().chunkShare().entry(level, chunk) : null;
            player.connection.weft$waitsFor = this.id;
            TapeStrip.waits = true;
            this.add(new Note(player, level, chunk, entry, this.pass));
        }

        /** The loop over the players is over. Returns how many packets there are. */
        private int noMore() {
            this.close();
            ++crowds;
            notes += this.size();
            return this.size();
        }

        private void flush() {
            if (this.isBusy()) {
                return;
            }
            this.finish();
            TapeStrip.waits = false; // what a listener sends from here on goes out at once, as in Paper
            this.handOut(piece -> {
                final Note note = (Note)piece;
                if (note.level.moonrise$getPlayerChunkLoader().isChunkSent(note.player.player, note.chunk.locX, note.chunk.locZ)) { // else a listener has just taken him away, and he was told to forget it
                    note.player.send(note.packet);
                }
            });
        }

        private void changes(@Nullable final BlockPos pos) {
            if (!this.hasUnsent()) {
                return;
            }
            if (pos == null || !this.isClosed()) { // more can come: whoever needs this chunk after the change compares it again, and nobody still waits with the old number
                this.finish();
                this.pass = nextPass();
                ++changed;
                return;
            }
            final int x = pos.getX() >> 4;
            final int z = pos.getZ() >> 4;
            final boolean[] any = new boolean[1];
            this.finish(piece -> {
                final LevelChunk chunk = ((Note)piece).chunk;
                return chunk.locX == x && chunk.locZ == z && (any[0] = true);
            });
            if (any[0]) {
                ++changed;
            }
        }

        // ---- what is about to be written, between the first player and the end of the chunk loop

        private void watch() {
            this.area.watch = this;
            Areas.askInPass(true);
        }

        private void end() {
            this.leave();
            if (this.area.watch == this) {
                this.area.watch = null;
                Areas.askInPass(false);
            } else {
                TrackerPass.forget(this); // it has begun since, and asks as well
            }
        }

        @Override
        public void outside(final Here here, final Cause cause, @Nullable final BlockPos pos) {
            ChunkSends.outside(here, cause, pos);
        }

        @Override
        public void writes(final Here here, final Entity entity, final Cause cause) {
        }

        @Override
        public void changesLists(final Here here, final Entity entity) {
        }

        @Override
        public void looksAt(final Here here, final Entity entity) {
        }

        @Override
        public void searches(final Here here, final Object type, final AABB box) {
        }

        @Override
        public void asked(final Here here, final AABB box) {
        }

        @Override
        public void looksAtPoints(final Here here) {
        }
    }

    // ---- every thread

    /** Whose players get their chunks. The main thread can be in code that belongs to no area while it helps. */
    public Area area() {
        return this.area;
    }

    @Override
    protected void work() {
        if (this.closed) {
            return;
        }
        this.inside.getAndIncrement();
        try {
            final int slot = Crew.slot();
            if (!this.closed && slot < this.threads) {
                final Here here = Here.now();
                final TurnState state = TurnState.now();
                here.area = this.area;
                state.area = Shared.isShared() ? this.area.areaState() : null;
                try {
                    this.take(slot);
                } finally {
                    here.area = null;
                    state.area = null;
                }
            }
        } finally {
            this.inside.getAndDecrement();
        }
    }

    /** From {@link PlayerChunkLoaderData#weft$sendBeside}. Players who come together need the same chunks, so each thread first looks for one that nobody has at hand. */
    public void send(final ServerGamePacketListenerImpl player, final ServerLevel level, final List<LevelChunk> chunks, final List<ChunkShare.Entry> entries) {
        for (int i = 0; i < chunks.size(); ++i) {
            entries.get(i).prepare(level, chunks.get(i), this.pass);
        }
        for (int i = 0; i < chunks.size(); ++i) {
            final long start = Picture.start();
            if (!entries.get(i).await(this.pass, () -> this.failure != null)) {
                return;
            }
            Picture.end(Picture.Piece.CHUNK, 0, start);
            player.send(entries.get(i).packet(level, chunks.get(i)));
        }
    }

    private void take(final int slot) {
        final Here here = Here.now();
        final TapeStrip tape = TapeStrips.of(slot);
        final TapeStrip outer = here.turn.strip;
        here.turn.strip = tape;
        try {
            for (int i; this.failure == null && (i = this.next.getAndIncrement()) < this.players.length; ) {
                final long start = Picture.start();
                tape.begin(i);
                this.players[i].weft$sendBeside(this);
                TapeStrips.end(tape, i);
                Picture.end(Picture.Piece.SENDS, i, start);
            }
        } catch (final Throwable thrown) {
            this.failure = thrown;
        } finally {
            here.turn.strip = outer;
        }
    }
}
