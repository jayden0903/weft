package weft.net;

import io.netty.channel.DefaultSelectStrategyFactory;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopTaskQueueFactory;
import io.netty.channel.MultithreadEventLoopGroup;
import io.netty.channel.SingleThreadEventLoop;
import io.netty.channel.epoll.EpollEventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.util.concurrent.DefaultEventExecutorChooserFactory;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.EventExecutorChooserFactory;
import io.netty.util.concurrent.RejectedExecutionHandlers;
import io.netty.util.concurrent.ThreadPerTaskExecutor;
import java.nio.channels.spi.SelectorProvider;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.Nullable;
import org.slf4j.LoggerFactory;
import weft.Switch;

/** The network threads of the server: how many there are, who uses which, and that each of them reads the {@link Tape}. */
public final class NetLoops {

    /** More threads than the 4 that Spigot sets if nobody has chosen a number. */
    private static final Switch MORE = Switch.of("nettyloops", true);
    private static final int SPIGOTS_DEFAULT = 4;
    private static final int PLAYERS = Math.max(1, Integer.getInteger("weft.net.playersPerLoop", 50));

    /** Never changed once written. */
    private static volatile Map<EventLoop, TapeReader> readers = Map.of();
    private static volatile TapeReader[] all = new TapeReader[0];

    private NetLoops() {
    }

    private static int count() {
        final int given = Integer.getInteger("weft.net.loops", 0);
        if (given > 0) {
            return given;
        }
        final int set = Integer.getInteger("io.netty.eventLoopThreads", 0);
        if (set != SPIGOTS_DEFAULT || !MORE.enabled()) {
            return 0; // Netty decides, by the same property
        }
        return Math.max(SPIGOTS_DEFAULT, Math.min(16, Runtime.getRuntime().availableProcessors() / 2));
    }

    /**
     * Fills the usual 4 event loops first. Spreading few players over more of them only costs: every one has to be woken up in
     * every tick, with cold caches. Another one is opened when there are {@link #PLAYERS} connections for each of the others.
     */
    private static final EventExecutorChooserFactory CHOOSER = loops -> {
        if (loops.length <= SPIGOTS_DEFAULT || Integer.getInteger("weft.net.loops", 0) > 0 || !(loops[0] instanceof SingleThreadEventLoop)) {
            return DefaultEventExecutorChooserFactory.INSTANCE.newChooser(loops);
        }
        final AtomicInteger turn = new AtomicInteger();
        return () -> {
            int connections = 0;
            for (final EventExecutor loop : loops) {
                connections += Math.max(0, ((SingleThreadEventLoop) loop).registeredChannels());
            }
            final int open = Math.max(SPIGOTS_DEFAULT, Math.min(loops.length, connections / PLAYERS + 1));
            final int start = Math.floorMod(turn.getAndIncrement(), open); // several may ask before the first one is registered
            EventExecutor best = null;
            int fewest = Integer.MAX_VALUE;
            for (int i = 0; i < open; ++i) {
                final EventExecutor loop = loops[(start + i) % open];
                final int channels = ((SingleThreadEventLoop) loop).registeredChannels();
                if (channels < fewest) {
                    fewest = channels;
                    best = loop;
                }
            }
            return best;
        };
    };

    public static NioEventLoopGroup nio(final ThreadFactory threads) {
        if (!Tape.SWITCH.enabled()) {
            return new NioEventLoopGroup(count(), new ThreadPerTaskExecutor(threads), CHOOSER, SelectorProvider.provider(), DefaultSelectStrategyFactory.INSTANCE);
        }
        final List<LoopQueue> queues = new ArrayList<>();
        final NioEventLoopGroup group = new NioEventLoopGroup(count(), new ThreadPerTaskExecutor(threads), CHOOSER,
            SelectorProvider.provider(), DefaultSelectStrategyFactory.INSTANCE, RejectedExecutionHandlers.reject(), factory(queues));
        connect(group, queues);
        return group;
    }

    public static EpollEventLoopGroup epoll(final ThreadFactory threads) {
        if (!Tape.SWITCH.enabled()) {
            return new EpollEventLoopGroup(count(), new ThreadPerTaskExecutor(threads), CHOOSER, DefaultSelectStrategyFactory.INSTANCE, RejectedExecutionHandlers.reject());
        }
        final List<LoopQueue> queues = new ArrayList<>();
        final EpollEventLoopGroup group = new EpollEventLoopGroup(count(), new ThreadPerTaskExecutor(threads), CHOOSER,
            DefaultSelectStrategyFactory.INSTANCE, RejectedExecutionHandlers.reject(), factory(queues));
        connect(group, queues);
        return group;
    }

    private static EventLoopTaskQueueFactory factory(final List<LoopQueue> queues) {
        return maxCapacity -> {
            final LoopQueue queue = new LoopQueue(maxCapacity);
            queues.add(queue);
            return queue;
        };
    }

    /** The queues were made in the order of the event loops. Each of them is asked whether it really got that one. */
    private static void connect(final MultithreadEventLoopGroup group, final List<LoopQueue> queues) {
        final List<EventLoop> loops = new ArrayList<>();
        for (final EventExecutor executor : group) {
            loops.add((EventLoop) executor);
        }
        if (loops.size() != queues.size()) {
            LoggerFactory.getLogger(NetLoops.class).warn("This Netty is not the one Weft knows, packets are sent to every player on their own");
            return;
        }
        for (int i = 0; i < loops.size(); ++i) {
            final EventLoop loop = loops.get(i);
            final LoopQueue queue = queues.get(i);
            queue.reader.loop = loop;
            loop.execute(() -> {
                if (queue.consumer == Thread.currentThread()) {
                    add(loop, queue.reader);
                } else {
                    LoggerFactory.getLogger(NetLoops.class).warn("An event loop does not use its queue, its players get every packet on its own");
                }
            });
        }
    }

    private static synchronized void add(final EventLoop loop, final TapeReader reader) {
        final Map<EventLoop, TapeReader> changed = new IdentityHashMap<>(readers);
        changed.put(loop, reader);
        readers = Collections.unmodifiableMap(changed);
        all = changed.values().toArray(new TapeReader[0]);
    }

    /** Null if the event loop is not one of the server. */
    @Nullable
    static TapeReader reader(final EventLoop loop) {
        return readers.get(loop);
    }

    // Weft start - heavy
    /** A packet goes to an event loop that is not Netty's, and nothing is known about it. */
    public static void sendsSingly() {
        LoopQueue.sendsSingly();
    }
    // Weft end - heavy

    static TapeReader[] readers() {
        return all;
    }

    static boolean hasReaders() {
        return all.length != 0;
    }
}
