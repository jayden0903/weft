package weft.text;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.Locale;
import java.util.SplittableRandom;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import weft.net.RandomItems;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class QuickTagTest {

    private static String written(final Tag tag) {
        final ByteBuf out = Unpooled.buffer();
        try {
            FriendlyByteBuf.writeNbt(out, tag);
            return io.netty.buffer.ByteBufUtil.hexDump(out);
        } catch (final RuntimeException e) {
            return e.toString();
        }
    }

    private static MutableComponent text(final SplittableRandom random, final int depth) {
        final MutableComponent out = random.nextInt(5) == 0 ? Component.empty() : Component.literal(random.nextInt(3000) == 0 ? "x".repeat(70_000) : RandomItems.word(random));
        if (random.nextInt(3) != 0) {
            Style style = RandomItems.style(random);
            style = random.nextInt(6) == 0 ? style.withUnderlined(random.nextBoolean()) : style;
            style = random.nextInt(6) == 0 ? style.withStrikethrough(random.nextBoolean()) : style;
            style = random.nextInt(6) == 0 ? style.withShadowColor(random.nextInt()) : style;
            style = random.nextInt(6) == 0 ? style.withFont(ResourceLocation.withDefaultNamespace("uniform")) : style;
            style = random.nextInt(6) == 0 ? style.withInsertion(RandomItems.word(random)) : style;
            out.setStyle(random.nextInt(10) == 0 ? style : style.withClickEvent(null));
        }
        for (int i = depth == 0 ? 0 : random.nextInt(5); i > 0; --i) {
            out.append(text(random, depth - 1));
        }
        return out;
    }

    @Test
    void sameBytesAsTheCodec() throws Exception {
        assumeTrue(QuickTag.SWITCH.on());
        final RegistryOps<Tag> ops = RandomItems.registries().createSerializationContext(NbtOps.INSTANCE);
        final SplittableRandom random = new SplittableRandom(28);
        int quick = 0;
        for (int i = 0; i < 40_000; ++i) {
            final Component text = i % 4 == 0 ? RandomItems.text(random) : text(random, i % 3);
            final Tag tag = QuickTag.of(text);
            if (tag == null) {
                continue;
            }
            ++quick;
            assertEquals(written(ComponentSerialization.CODEC.encodeStart(ops, text).getOrThrow()), written(tag), text::toString);
            assertEquals(written(ComponentSerialization.localizedCodec(Locale.KOREA).encodeStart(ops, text).getOrThrow()), written(tag), text::toString);
        }
        assertTrue(quick > 20_000, () -> "too few");
    }

    @Test
    void theRestIsLeftToTheCodec() {
        assertNull(QuickTag.of(Component.translatable("item.minecraft.diamond_sword")));
        assertNull(QuickTag.of(Component.literal("a").append(Component.keybind("key.jump"))));
        assertNull(QuickTag.of(new io.papermc.paper.adventure.AdventureComponent(net.kyori.adventure.text.Component.text("a"))));
    }
}
