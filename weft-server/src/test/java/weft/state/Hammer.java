package weft.state;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/** Lets many threads do their thing at the same time, each again and again, until the time is over or one of them finds something wrong. */
final class Hammer {

    private static final long MILLIS = Long.getLong("hammer.ms", 300L);
    static final int WRITERS = Integer.getInteger("hammer.writers", 4);
    static final int READERS = Integer.getInteger("hammer.readers", 4);

    /** One round of a thread. */
    @FunctionalInterface
    interface Work {
        void run(SplittableRandom random);
    }

    private final String name;
    private final List<Work> writers = new ArrayList<>();
    private final List<Work> readers = new ArrayList<>();

    Hammer(final String name) {
        this.name = name;
    }

    Hammer writer(final Work work) {
        this.writers.add(work);
        return this;
    }

    Hammer readers(final Work work) {
        for (int i = 0; i < READERS; ++i) {
            this.readers.add(work);
        }
        return this;
    }

    /** For things that ask which thread it is. */
    static void onTickThread(final Runnable what) {
        final AtomicReference<Throwable> wrong = new AtomicReference<>();
        final Thread thread = new TickThread(what, "alone");
        thread.setUncaughtExceptionHandler((which, thrown) -> wrong.set(thrown));
        thread.start();
        try {
            thread.join();
        } catch (final InterruptedException interrupted) {
            throw new AssertionError(interrupted);
        }
        if (wrong.get() != null) {
            throw new AssertionError(wrong.get());
        }
    }

    /** All at once, with the tables in the state for several threads. */
    void go() {
        Shared.begin(List.of());
        try {
            this.goAnyway();
        } finally {
            Shared.end();
        }
    }

    private void goAnyway() {
        final List<Work> all = new ArrayList<>(this.writers);
        all.addAll(this.readers);
        final long[] rounds = new long[all.size()];
        final AtomicReference<Throwable> wrong = new AtomicReference<>();
        final CountDownLatch start = new CountDownLatch(1);
        final List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < all.size(); ++i) {
            final int number = i;
            final Thread thread = new TickThread(() -> {
                final SplittableRandom random = new SplittableRandom(number);
                try {
                    start.await();
                    final long end = System.nanoTime() + MILLIS * 1_000_000L;
                    long done = 0L;
                    while (wrong.get() == null && ((done & 15L) != 0L || System.nanoTime() < end)) {
                        all.get(number).run(random);
                        ++done;
                    }
                    rounds[number] = done;
                } catch (final Throwable thrown) {
                    wrong.compareAndSet(null, thrown);
                }
            }, this.name + " " + number);
            thread.setDaemon(true);
            threads.add(thread);
            thread.start();
        }
        start.countDown();
        try {
            for (final Thread thread : threads) {
                thread.join(MILLIS + 20_000L);
                if (thread.isAlive()) {
                    final Throwable where = new AssertionError(thread.getName() + " does not come to an end");
                    where.setStackTrace(thread.getStackTrace());
                    wrong.compareAndSet(null, where);
                }
            }
        } catch (final InterruptedException interrupted) {
            throw new AssertionError(interrupted);
        }
        long writes = 0L;
        long reads = 0L;
        for (int i = 0; i < rounds.length; ++i) {
            if (i < this.writers.size()) {
                writes += rounds[i];
            } else {
                reads += rounds[i];
            }
        }
        System.out.printf("%-28s %d writers %,12d changes   %d readers %,12d looks%n", this.name, this.writers.size(), writes, this.readers.size(), reads);
        if (wrong.get() != null) {
            throw new AssertionError(this.name + ": " + wrong.get(), wrong.get());
        }
    }
}
