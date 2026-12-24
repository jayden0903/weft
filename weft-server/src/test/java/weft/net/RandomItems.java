package weft.net;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import io.papermc.paper.configuration.GlobalConfiguration;
import it.unimi.dsi.fastutil.ints.IntList;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.random.RandomGenerator;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ChargedProjectiles;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.item.component.FireworkExplosion;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.item.component.Unbreakable;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.item.equipment.trim.ArmorTrim;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import net.minecraft.world.level.saveddata.maps.MapId;
import org.bukkit.craftbukkit.CraftRegistry;
import org.mockito.Mockito;

/** Every kind of item with components of every kind, as scripts and loot tables make them. */
public final class RandomItems {

    private static RegistryAccess.Frozen registries;

    private RandomItems() {
    }

    /** The registries of a server with nothing but the game's own data. */
    public static synchronized RegistryAccess.Frozen registries() throws Exception {
        if (registries == null) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            TapeConnectionTest.configure();
            final PackRepository packs = ServerPacksSource.createVanillaTrustedRepository();
            packs.reload();
            final MultiPackResourceManager data = new MultiPackResourceManager(PackType.SERVER_DATA, packs.getAvailablePacks().stream().filter(pack -> pack.getId().equals("vanilla")).map(Pack::open).toList());
            final LayeredRegistryAccess<RegistryLayer> layers = RegistryLayer.createRegistryAccess();
            final List<Registry.PendingTags<?>> tags = TagLoader.loadTagsForExistingRegistries(data, layers.getLayer(RegistryLayer.STATIC));
            final RegistryAccess.Frozen loaded = RegistryDataLoader.load(data, TagLoader.buildUpdatedLookups(layers.getAccessForLoading(RegistryLayer.WORLDGEN), tags), RegistryDataLoader.WORLDGEN_REGISTRIES);
            registries = layers.replaceFrom(RegistryLayer.WORLDGEN, loaded).compositeAccess().freeze();
            tags.forEach(Registry.PendingTags::apply);
            if (CraftRegistry.getMinecraftRegistry() == null) {
                CraftRegistry.setMinecraftRegistry(registries);
            }
            // what Paper hides of an item is made ready with the registries of the running server
            final Field running = MinecraftServer.class.getDeclaredField("SERVER");
            running.setAccessible(true);
            final Object before = running.get(null);
            final MinecraftServer server = Mockito.mock(MinecraftServer.class);
            Mockito.when(server.registryAccess()).thenReturn(registries);
            running.set(null, server);
            Class.forName("io.papermc.paper.util.ItemComponentSanitizer");
            running.set(null, before);
            final GlobalConfiguration settings = GlobalConfiguration.get();
            if (settings.anticheat == null) {
                settings.anticheat = settings.new Anticheat();
                settings.anticheat.obfuscation = settings.anticheat.new Obfuscation();
                settings.anticheat.obfuscation.items = settings.anticheat.obfuscation.new Items();
                settings.anticheat.obfuscation.items.bindDataSanitizer();
            }
        }
        return registries;
    }

    public static RegistryFriendlyByteBuf buffer() {
        return new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), registries);
    }

    /** Anything that a name can be: plain, with parts, translated, of the game or of a plugin. */
    public static Component text(final RandomGenerator random) {
        return switch (random.nextInt(8)) {
            case 0 -> adventure(random);
            case 1 -> Component.translatable("item.minecraft.diamond_sword").withStyle(ChatFormatting.AQUA);
            case 2 -> plain(random, 2).append(Component.keybind("key.jump"));
            case 3 -> plain(random, 0).withStyle(style -> style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, plain(random, 1))));
            default -> plain(random, 2);
        };
    }

    public static MutableComponent plain(final RandomGenerator random, final int depth) {
        final MutableComponent out = random.nextInt(6) == 0 ? Component.empty() : Component.literal(word(random));
        out.setStyle(style(random));
        for (int i = depth == 0 ? 0 : random.nextInt(4); i > 0; --i) {
            out.append(plain(random, depth - 1));
        }
        return out;
    }

    private static Component adventure(final RandomGenerator random) {
        return new io.papermc.paper.adventure.AdventureComponent(net.kyori.adventure.text.Component.text(word(random), NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false)
            .append(net.kyori.adventure.text.Component.text(word(random))));
    }

    public static Style style(final RandomGenerator random) {
        Style style = Style.EMPTY;
        if (random.nextBoolean()) {
            style = random.nextBoolean() ? style.withColor(ChatFormatting.getById(random.nextInt(16))) : style.withColor(random.nextInt(1 << 24));
        }
        if (random.nextBoolean()) {
            style = style.withItalic(random.nextBoolean());
        }
        if (random.nextInt(4) == 0) {
            style = style.withBold(true).withObfuscated(random.nextBoolean());
        }
        if (random.nextInt(10) == 0) {
            style = style.withInsertion(word(random)).withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/" + word(random)));
        }
        return style;
    }

    public static String word(final RandomGenerator random) {
        final String[] some = {"검", "Schärfe IV", "§c빨간", "\uD83D\uDDE1 ⚔", "", " ", "\0null", "a".repeat(200), "Loot", "\"'\\", "공격력 +12"};
        return random.nextInt(3) == 0 ? some[random.nextInt(some.length)] : Long.toString(random.nextLong(), 36);
    }

    public static ItemLore lore(final RandomGenerator random) {
        final List<Component> lines = new ArrayList<>();
        final boolean simple = random.nextBoolean();
        for (int i = random.nextInt(12); i > 0; --i) {
            lines.add(simple ? plain(random, 2) : text(random));
        }
        return new ItemLore(lines);
    }

    private static <T> Holder<T> any(final RandomGenerator random, final ResourceKey<Registry<T>> key) {
        final Registry<T> registry = registries.lookupOrThrow(key);
        return registry.get(random.nextInt(registry.size())).orElseThrow();
    }

    /** The item of this number with some components. */
    public static ItemStack item(final RandomGenerator random, final int number, final int depth) {
        final ItemStack out = new ItemStack(BuiltInRegistries.ITEM.byId(number), 1 + random.nextInt(64));
        if (out.isEmpty()) {
            return out;
        }
        if (random.nextBoolean()) {
            out.set(DataComponents.CUSTOM_NAME, text(random));
        }
        if (random.nextBoolean()) {
            out.set(DataComponents.LORE, lore(random));
        }
        for (int i = random.nextInt(5); i > 0; --i) {
            put(random, out, depth);
        }
        if (random.nextInt(4) == 0 && !out.getComponents().isEmpty()) {
            out.remove(out.getComponents().iterator().next().type()); // "without" is written, too
        }
        return out;
    }

    private static List<ItemStack> items(final RandomGenerator random, final int depth) {
        final List<ItemStack> out = new ArrayList<>();
        for (int i = depth == 0 ? 0 : random.nextInt(5); i > 0; --i) {
            final ItemStack one = item(random, random.nextInt(BuiltInRegistries.ITEM.size()), depth - 1);
            if (!one.isEmpty()) {
                out.add(one);
            }
        }
        return out;
    }

    private static CompoundTag tag(final RandomGenerator random) {
        final CompoundTag out = new CompoundTag();
        out.putString("id", "minecraft:pig");
        out.putInt(word(random), random.nextInt());
        out.putLongArray("longs", new long[]{random.nextLong(), 0L});
        final CompoundTag inner = new CompoundTag();
        inner.putDouble("d", random.nextDouble());
        inner.putByteArray("b", new byte[]{1, 2, (byte) random.nextInt()});
        out.put("inner", inner);
        return out;
    }

    private static ItemEnchantments enchantments(final RandomGenerator random) {
        final ItemEnchantments.Mutable out = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
        for (int i = random.nextInt(6); i >= 0; --i) {
            out.set(any(random, Registries.ENCHANTMENT), 1 + random.nextInt(255));
        }
        return out.toImmutable();
    }

    private static void put(final RandomGenerator random, final ItemStack out, final int depth) {
        switch (random.nextInt(27)) {
            case 0 -> out.set(DataComponents.ENCHANTMENTS, enchantments(random));
            case 1 -> out.set(DataComponents.STORED_ENCHANTMENTS, enchantments(random).withTooltip(false));
            case 2 -> out.set(DataComponents.DAMAGE, random.nextInt(2000));
            case 3 -> out.set(DataComponents.UNBREAKABLE, new Unbreakable(random.nextBoolean()));
            case 4 -> out.set(DataComponents.ITEM_NAME, text(random));
            case 5 -> out.set(DataComponents.ITEM_MODEL, ResourceLocation.withDefaultNamespace(Long.toString(random.nextLong() >>> 1, 36)));
            case 6 -> out.set(DataComponents.RARITY, Rarity.values()[random.nextInt(4)]);
            case 7 -> out.set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(List.of(random.nextFloat()), List.of(random.nextBoolean()), List.of(word(random)), List.of(random.nextInt())));
            case 8 -> out.set(DataComponents.REPAIR_COST, random.nextInt(100));
            case 9 -> out.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, random.nextBoolean());
            case 10 -> out.set(DataComponents.DYED_COLOR, new DyedItemColor(random.nextInt(1 << 24), random.nextBoolean()));
            case 11 -> out.set(DataComponents.MAP_ID, new MapId(random.nextInt(1000)));
            case 12 -> out.set(DataComponents.CHARGED_PROJECTILES, ChargedProjectiles.of(items(random, depth)));
            case 13 -> out.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(items(random, depth)));
            case 14 -> out.set(DataComponents.POTION_CONTENTS, new PotionContents(random.nextBoolean() ? Optional.of(any(random, Registries.POTION)) : Optional.empty(), random.nextBoolean() ? Optional.of(random.nextInt()) : Optional.empty(),
                List.of(new MobEffectInstance(any(random, Registries.MOB_EFFECT), random.nextInt(9999), random.nextInt(5), random.nextBoolean(), random.nextBoolean())), Optional.empty()));
            case 15 -> out.set(DataComponents.TRIM, new ArmorTrim(any(random, Registries.TRIM_MATERIAL), any(random, Registries.TRIM_PATTERN), random.nextBoolean()));
            case 16 -> out.set(DataComponents.CUSTOM_DATA, CustomData.of(tag(random)));
            case 17 -> out.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items(random, depth)));
            case 18 -> out.set(DataComponents.FIREWORKS, new Fireworks(random.nextInt(4), List.of(new FireworkExplosion(FireworkExplosion.Shape.BURST, IntList.of(random.nextInt(1 << 24)), IntList.of(), true, false))));
            case 19 -> {
                final GameProfile profile = new GameProfile(new UUID(random.nextLong(), random.nextLong()), "Player" + random.nextInt(100));
                profile.getProperties().put("textures", new Property("textures", Long.toString(random.nextLong(), 36), random.nextBoolean() ? "signed" : null));
                out.set(DataComponents.PROFILE, new ResolvableProfile(profile));
            }
            case 20 -> out.set(DataComponents.BANNER_PATTERNS, new BannerPatternLayers(List.of(new BannerPatternLayers.Layer(any(random, Registries.BANNER_PATTERN), DyeColor.byId(random.nextInt(16))))));
            case 21 -> out.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough("Title"), "me", random.nextInt(3), List.of(Filterable.passThrough(text(random))), true));
            case 22 -> out.set(DataComponents.ATTRIBUTE_MODIFIERS, new ItemAttributeModifiers(List.of(new ItemAttributeModifiers.Entry(any(random, Registries.ATTRIBUTE), modifier(random), EquipmentSlotGroup.values()[random.nextInt(EquipmentSlotGroup.values().length)])), random.nextBoolean()));
            case 23 -> out.set(DataComponents.ENTITY_DATA, CustomData.of(tag(random)));
            case 24 -> out.set(DataComponents.HIDE_ADDITIONAL_TOOLTIP, net.minecraft.util.Unit.INSTANCE);
            case 25 -> out.set(DataComponents.MAX_STACK_SIZE, 1 + random.nextInt(99));
            default -> out.set(DataComponents.CONSUMABLE, Items.POTION.components().get(DataComponents.CONSUMABLE));
        }
    }

    public static AttributeModifier modifier(final RandomGenerator random) {
        return new AttributeModifier(ResourceLocation.withDefaultNamespace(random.nextInt(3) == 0 ? "sprinting" : "m" + random.nextInt(1000)), random.nextDouble(),
            AttributeModifier.Operation.valueOf(new String[]{"add_value", "add_multiplied_base", "add_multiplied_total"}[random.nextInt(3)].toUpperCase(Locale.ROOT)));
    }
}
