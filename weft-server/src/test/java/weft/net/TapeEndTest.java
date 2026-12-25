package weft.net;

import io.netty.channel.EventLoop;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** At the end of a tick every event loop flushes. Not all of them are woken by the server thread. */
class TapeEndTest {

    private static final class Loop {

        final TapeReader reader = new LoopQueue(16).reader;
        final List<Runnable> tasks = new ArrayList<>();

        Loop() {
            this.reader.loop = Mockito.mock(EventLoop.class);
            Mockito.doAnswer(call -> this.tasks.add(call.getArgument(0))).when(this.reader.loop).execute(Mockito.any());
        }

        void run() {
            List.copyOf(this.tasks).forEach(Runnable::run);
        }
    }

    /** One is in a handler of a plugin that waits for a database, for example. Its queue is empty, so it looks as if it slept. The players of the others must not wait for that. */
    @Test
    void oneThatStandsHoldsUpNobodyElse() {
        for (int count = 1; count < 7; ++count) {
            for (int stands = -1; stands < count; ++stands) {
                final List<Loop> loops = new ArrayList<>();
                for (int i = 0; i < count; ++i) {
                    loops.add(new Loop());
                }
                Tape.tell(loops.stream().map(loop -> loop.reader).toArray(TapeReader[]::new), true);
                for (int i = 0; i < count; ++i) {
                    if (i != stands && !loops.get(i).tasks.isEmpty()) {
                        loops.get(i).run();
                    }
                }
                for (final Loop loop : loops) {
                    assertEquals(1, loop.tasks.size(), count + " event loops, " + stands + " stands");
                }
            }
        }
    }
}
