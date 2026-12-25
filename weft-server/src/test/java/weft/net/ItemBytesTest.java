package weft.net;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import weft.Weft;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ItemBytesTest {

    @BeforeAll
    static void start() throws Exception {
        assumeTrue(ItemBytes.SWITCH.enabled());
        RandomItems.registries();
    }

    private static byte[] bytes(final RegistryFriendlyByteBuf buffer) {
        final byte[] out = new byte[buffer.readableBytes()];
        buffer.readBytes(out);
        return out;
    }

    private static byte[] item(final ItemStack item) {
        final RegistryFriendlyByteBuf buffer = RandomItems.buffer();
        ItemStack.OPTIONAL_STREAM_CODEC.encode(buffer, item);
        return bytes(buffer);
    }

    /** What the codec of the game writes. */
    private static <T> byte[] plain(final DataComponentType<T> type, final T value) {
        final RegistryFriendlyByteBuf buffer = RandomItems.buffer();
        type.streamCodec().encode(buffer, value);
        return bytes(buffer);
    }

    private static <T> byte[] kept(final DataComponentType<T> type, final T value) {
        final RegistryFriendlyByteBuf buffer = RandomItems.buffer();
        buffer.writeByte(7); // not at the beginning
        ItemBytes.encode(buffer, type, value);
        buffer.readByte();
        return bytes(buffer);
    }

    @Test
    void allItemsAreWrittenAsBefore() {
        final SplittableRandom random = new SplittableRandom(14);
        int found = 0;
        for (int round = 0; round < 6; ++round) {
            for (int number = 0; number < BuiltInRegistries.ITEM.size(); ++number) {
                final ItemStack item = RandomItems.item(random, number, 2);
                if (item.isEmpty()) {
                    continue;
                }
                final byte[] first = item(item); // nobody has seen these texts yet, so the codecs write them
                assertArrayEquals(first, item(item.copy()), item::toString); // the same texts again
                final Component name = item.get(DataComponents.CUSTOM_NAME);
                if (name != null) {
                    found += ItemBytes.has(name) ? 1 : 0;
                    assertArrayEquals(plain(DataComponents.CUSTOM_NAME, name), kept(DataComponents.CUSTOM_NAME, name));
                }
                final ItemLore lore = item.get(DataComponents.LORE);
                if (lore != null) {
                    found += ItemBytes.has(lore) ? 1 : 0;
                    assertArrayEquals(plain(DataComponents.LORE, lore), kept(DataComponents.LORE, lore));
                }
            }
        }
        assertTrue(found > 5000, "kept " + found);
    }

    @Test
    void whatChangesIsWrittenAgain() {
        assumeFalse(Weft.VERIFY); // it would complain, rightly
        final MutableComponent part = Component.literal("part");
        final MutableComponent name = Component.literal("name").append(part);
        final List<Runnable> changes = List.of(
            () -> name.append("more"), () -> name.setStyle(name.getStyle().withColor(ChatFormatting.RED)), () -> part.withStyle(ChatFormatting.BOLD),
            () -> part.append(Component.literal("deep").withStyle(ChatFormatting.BLUE)), () -> name.getSiblings().set(0, Component.literal("other")), () -> name.getSiblings().clear());
        for (final Runnable change : changes) {
            kept(DataComponents.CUSTOM_NAME, name);
            assertTrue(ItemBytes.has(name));
            change.run();
            assertFalse(ItemBytes.has(name));
            assertArrayEquals(plain(DataComponents.CUSTOM_NAME, name), kept(DataComponents.CUSTOM_NAME, name));
        }

        final List<Component> lines = new ArrayList<>(List.of(Component.literal("a"), Component.literal("b").append("c")));
        final ItemLore lore = new ItemLore(lines); // as an item meta does it
        final List<Runnable> edits = List.of(
            () -> lines.add(Component.literal("d")), () -> lines.set(0, Component.literal("a")), () -> lines.remove(1), () -> ((MutableComponent) lines.get(0)).append("x"),
            () -> ((MutableComponent) lines.get(1)).setStyle(((MutableComponent) lines.get(1)).getStyle().withItalic(false)), lines::clear);
        for (final Runnable edit : edits) {
            kept(DataComponents.LORE, lore);
            assertTrue(ItemBytes.has(lore));
            edit.run();
            assertFalse(ItemBytes.has(lore));
            assertArrayEquals(plain(DataComponents.LORE, lore), kept(DataComponents.LORE, lore));
        }
    }

    /** A color with a name equals the one without, and both are written in their own way. */
    @Test
    void whatSaysTheSameHasTheSameBytes() {
        final SplittableRandom random = new SplittableRandom(28);
        for (int i = 0; i < 3000; ++i) {
            final long seed = random.nextLong();
            final ItemLore one = RandomItems.lore(new SplittableRandom(seed)), two = RandomItems.lore(new SplittableRandom(seed));
            assertArrayEquals(plain(DataComponents.LORE, one), kept(DataComponents.LORE, one));
            assertArrayEquals(plain(DataComponents.LORE, two), kept(DataComponents.LORE, two));
        }
        final int red = ChatFormatting.RED.getColor();
        for (int round = 0; round < 3; ++round) {
            for (final Component name : List.of(Component.literal("x").withStyle(ChatFormatting.RED), Component.literal("x").withStyle(style -> style.withColor(net.minecraft.network.chat.TextColor.fromRgb(red))),
                Component.literal("x").append("y"), Component.literal("x").append(Component.empty().append("y")), Component.literal("xy"), Component.literal("x").append(Component.literal("y")).append(""))) {
                assertArrayEquals(plain(DataComponents.CUSTOM_NAME, name), kept(DataComponents.CUSTOM_NAME, name), name::toString);
                assertArrayEquals(plain(DataComponents.ITEM_NAME, name), kept(DataComponents.ITEM_NAME, name), name::toString);
            }
        }
    }

    @Test
    void whatIsNotTheSameForEverybodyIsNotKept() {
        for (final Component text : List.of(Component.translatable("item.minecraft.stick"), Component.literal("a").append(Component.translatable("item.minecraft.stick")), Component.score("a", "b"),
            Component.literal("a").withStyle(style -> style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_ITEM, new HoverEvent.ItemStackInfo(new ItemStack(net.minecraft.world.item.Items.STICK))))))) {
            assertArrayEquals(plain(DataComponents.ITEM_NAME, text), kept(DataComponents.ITEM_NAME, text));
            assertFalse(ItemBytes.has(text));
            final ItemLore lore = new ItemLore(List.of(Component.literal("first"), text));
            assertArrayEquals(plain(DataComponents.LORE, lore), kept(DataComponents.LORE, lore));
            assertFalse(ItemBytes.has(lore));
        }
        final Component long_ = Component.literal("x".repeat(9000));
        assertArrayEquals(plain(DataComponents.ITEM_NAME, long_), kept(DataComponents.ITEM_NAME, long_));
        assertFalse(ItemBytes.has(long_));
    }

    @Test
    void anErrorIsAnErrorEachTime() {
        final ItemLore broken = new ItemLore(List.of(Component.literal("a"), Component.literal("x".repeat(70_000)))); // too long for a tag
        final Executable write = () -> ItemBytes.encode(RandomItems.buffer(), DataComponents.LORE, broken);
        final String first = message(write);
        final String second = message(write);
        final String paper = message(() -> DataComponents.LORE.streamCodec().encode(RandomItems.buffer(), broken));
        assertTrue(java.util.Objects.equals(first, paper) && java.util.Objects.equals(second, paper), () -> first + " / " + second + " / " + paper);
        assertFalse(ItemBytes.has(broken));
    }

    private static String message(final Executable run) {
        try {
            run.execute();
            return null;
        } catch (final Throwable e) {
            return e.toString();
        }
    }

    @Test
    void manyThreads() throws Exception {
        final SplittableRandom random = new SplittableRandom(3);
        final List<ItemLore> lores = new ArrayList<>();
        final List<byte[]> expected = new ArrayList<>();
        for (int i = 0; i < 6000; ++i) { // more than there are places
            lores.add(RandomItems.lore(random));
            expected.add(plain(DataComponents.LORE, lores.getLast()));
        }
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < 2; ++t) {
            final SplittableRandom own = random.split();
            threads.add(new Thread(() -> {
                try {
                    for (int i = 0; i < 60_000; ++i) {
                        final int which = own.nextInt(own.nextBoolean() ? 200 : lores.size());
                        assertArrayEquals(expected.get(which), kept(DataComponents.LORE, lores.get(which)));
                    }
                } catch (final Throwable e) {
                    failure.set(e);
                }
            }));
        }
        threads.forEach(Thread::start);
        for (final Thread thread : threads) {
            thread.join();
        }
        assertNull(failure.get());
    }
}
