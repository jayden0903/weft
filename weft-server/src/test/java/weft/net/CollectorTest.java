package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.MessageToMessageEncoder;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import net.minecraft.network.CompressionEncoder;
import net.minecraft.network.Varint21LengthFieldPrepender;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a plugin's handler passes on reaches the socket as the same bytes, whether or not it is collected on the way. */
class CollectorTest {

    /** Looks at every packet and passes it on, as anti-cheats do. */
    private static final class Plugin extends MessageToMessageEncoder<ByteBuf> {
        @Override
        protected void encode(final ChannelHandlerContext context, final ByteBuf packet, final List<Object> out) {
            out.add(packet.retain());
        }
    }

    private static EmbeddedChannel channel(final boolean collects) throws Exception {
        final Varint21LengthFieldPrepender prepender;
        if (collects) {
            final Method create = Varint21LengthFieldPrepender.class.getDeclaredMethod("weft$create");
            create.setAccessible(true);
            prepender = (Varint21LengthFieldPrepender) create.invoke(null);
        } else {
            prepender = new Varint21LengthFieldPrepender();
        }
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast("prepender", prepender).addLast("compress", new CompressionEncoder(256)).addLast("plugin", new Plugin());
        if (collects) {
            prepender.weft$collector().setPlay(channel.pipeline().context(prepender), true);
        }
        return channel;
    }

    private static int buffers;

    private static byte[] sent(final EmbeddedChannel channel) {
        final ByteBuf all = Unpooled.buffer();
        buffers = 0;
        for (ByteBuf part; (part = channel.readOutbound()) != null; part.release()) {
            all.writeBytes(part);
            ++buffers;
        }
        return ByteBufUtil.getBytes(all);
    }

    @Test
    void sameBytes() throws Exception {
        final SplittableRandom random = new SplittableRandom(5L);
        final EmbeddedChannel collects = channel(true);
        final EmbeddedChannel plain = channel(false);
        final List<ByteBuf> packets = new ArrayList<>();
        final List<ChannelFuture> written = new ArrayList<>();
        int fewer = 0;
        for (int round = 0; round < 100; ++round) {
            for (int i = random.nextInt(60); i >= 0; --i) {
                final int kind = random.nextInt(100);
                final byte[] bytes = new byte[kind < 80 ? 1 + random.nextInt(60) : kind < 95 ? 250 + random.nextInt(12) : random.nextInt(1, 40_000)];
                for (int k = 0; k < bytes.length; ++k) {
                    bytes[k] = (byte) random.nextInt(kind % 2 == 0 ? 256 : 4);
                }
                for (final EmbeddedChannel channel : new EmbeddedChannel[] {collects, plain}) {
                    final ByteBuf packet = channel.alloc().directBuffer().writeBytes(bytes);
                    packets.add(packet);
                    written.add(channel.write(packet));
                }
            }
            collects.flush();
            plain.flush();
            final byte[] first = sent(collects);
            final int few = buffers;
            assertArrayEquals(sent(plain), first);
            fewer += buffers - few;
        }
        assertTrue(fewer > 1500, "collected: " + fewer);
        for (final ByteBuf packet : packets) {
            assertEquals(0, packet.refCnt());
        }
        for (final ChannelFuture future : written) {
            assertTrue(future.isSuccess());
        }
        collects.finishAndReleaseAll();
        plain.finishAndReleaseAll();
    }

    /** What was written before a connection closes is not kept. */
    @Test
    void closed() throws Exception {
        final EmbeddedChannel channel = channel(true);
        final ByteBuf packet = channel.alloc().directBuffer().writeInt(7);
        final ChannelFuture written = channel.write(packet);
        channel.close();
        final ByteBuf late = channel.alloc().directBuffer().writeInt(8);
        final ChannelFuture afterwards = channel.write(late);
        channel.runPendingTasks();
        assertEquals(0, packet.refCnt());
        assertEquals(0, late.refCnt());
        assertTrue(written.isDone());
        assertTrue(afterwards.isDone() && !afterwards.isSuccess());
        channel.finishAndReleaseAll();
    }
}
