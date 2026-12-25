package weft.compat.grim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.DefaultEventLoop;
import java.util.List;
import java.util.SplittableRandom;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import org.junit.jupiter.api.Test;

class TextsTest {

    private static final List<String> NAMES = List.of("text", "extra", "color", "shadow_color", "bold", "italic", "font", "");

    private static Tag tag(final SplittableRandom random, final int depth) {
        return switch (random.nextInt(depth > 4 ? 3 : 5)) {
            case 0 -> StringTag.valueOf("t\u00e4xt\0".repeat(random.nextInt(4)));
            case 1 -> ByteTag.valueOf(random.nextBoolean());
            case 2 -> IntTag.valueOf(random.nextInt());
            case 3 -> compound(random, depth + 1);
            default -> {
                final ListTag list = new ListTag();
                for (int i = random.nextInt(4); i > 0; --i) {
                    list.add(compound(random, depth + 1));
                }
                yield list;
            }
        };
    }

    private static CompoundTag compound(final SplittableRandom random, final int depth) {
        final CompoundTag out = new CompoundTag();
        for (int i = random.nextInt(5); i > 0; --i) {
            out.put(NAMES.get(random.nextInt(NAMES.size())), tag(random, depth));
        }
        return out;
    }

    private static byte[] bytes(final Tag tag) throws Exception {
        final ByteBuf buffer = Unpooled.buffer();
        NbtIo.writeAnyTag(tag, new io.netty.buffer.ByteBufOutputStream(buffer));
        final byte[] out = new byte[buffer.readableBytes()];
        buffer.readBytes(out);
        return out;
    }

    @Test
    void theLengthIsThatOfTheTag() throws Exception {
        final SplittableRandom random = new SplittableRandom(5);
        for (int i = 0; i < 20_000; ++i) {
            final byte[] whole = bytes(random.nextInt(8) == 0 ? StringTag.valueOf("only text") : compound(random, 0));
            final byte[] more = java.util.Arrays.copyOf(whole, whole.length + 9);
            java.util.Arrays.fill(more, whole.length, more.length, (byte) random.nextInt());
            assertEquals(whole.length, Texts.length(more, more.length));
            assertEquals(whole.length, Texts.length(more, whole.length));
            assertEquals(-1, Texts.length(more, random.nextInt(whole.length)));
            more[random.nextInt(whole.length)] ^= (byte) (1 << random.nextInt(8));
            assertTrue(Texts.length(more, more.length) <= more.length); // broken, and no error
        }
    }

    @Test
    void whatAsksForMoreThanTheBytesIsNotKept() throws Exception {
        for (final String name : List.of("hover_event", "hoverEvent", "click_event", "player", "score", "nbt", "separator", "Text", "tex")) {
            final CompoundTag inner = new CompoundTag();
            inner.putString("text", "a");
            inner.put(name, new CompoundTag());
            final CompoundTag tag = new CompoundTag();
            tag.put("with", inner);
            final byte[] bytes = bytes(tag);
            assertEquals(-1, Texts.length(bytes, bytes.length), name);
        }
        assertEquals(-1, Texts.length(new byte[] {0}, 1));
        assertEquals(-1, Texts.length(new byte[] {11, 0, 0, 0, 0}, 5));
    }

    @Test
    void aTextIsFoundByItsBytesAndItsVersion() throws Exception {
        assumeTrue(Texts.SWITCH.enabled());
        final DefaultEventLoop loop = new DefaultEventLoop();
        try {
            loop.submit(() -> {
                final CompoundTag tag = new CompoundTag();
                tag.putString("text", "found by its bytes");
                final byte[] bytes = bytes(tag);
                final Object version = new Object(), text = new Object();
                final ByteBuf first = Unpooled.wrappedBuffer(new byte[] {1, 2}, bytes, new byte[] {3}).readerIndex(2);
                assertNull(Texts.find(first, version));
                assertEquals(2, first.readerIndex());
                first.skipBytes(bytes.length);
                Texts.keep(first, 2, version, text);
                final ByteBuf second = Unpooled.wrappedBuffer(bytes, new byte[] {9, 9});
                assertSame(text, Texts.find(second, version));
                assertEquals(bytes.length, second.readerIndex());
                assertNull(Texts.find(second.readerIndex(0), new Object()));
                // read to another place than it ends: nothing is kept
                final Object other = new Object();
                assertNull(Texts.find(second.readerIndex(0), other));
                second.skipBytes(3);
                Texts.keep(second, 0, other, text);
                assertNull(Texts.find(second.readerIndex(0), other));
                return null;
            }).get();
        } finally {
            Texts.forget();
            loop.shutdownGracefully(0, 0, java.util.concurrent.TimeUnit.SECONDS);
        }
    }
}
