package weft.player;

import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.Holder;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.Unit;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentEffectComponents;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.Level;
import weft.Switch;
import weft.Weft;
import weft.entity.ClassInfo;

/**
 * Whether anything has changed in what a player carries. In every tick a player compares 46 slots with what the client has
 * and with what it was, looks for maps, for items that want to be ticked, for enchantments that work all the time, and
 * compares the equipment. Nearly always, nothing has happened to any of it.
 *
 * <p>{@link #changes} counts whatever could give another result: a slot that is written, and any change of a stack that
 * this object has {@link #claim claimed}. A stack tells only the one who claimed it last, and that one tells the one
 * before, so a stack in two inventories makes both of them look every time.</p>
 *
 * <p>One thread at a time, the one that ticks the player.</p>
 */
public final class Baggage {

    public static final Switch SWITCH = Switch.of("baggage", true);

    // what the player may have
    public static final int MAP = 1;
    /** Something with an {@code inventoryTick}, or something that was just picked up. */
    public static final int TICKED = 2;
    /** Something with an enchantment that works all the time. */
    public static final int ENCHANTED = 4;
    public static final int TURTLE_HELMET = 8;
    /** Something was just picked up. That ends without a word. */
    private static final int POPS = 16;

    /** In case that a plugin finds a way to change a stack that nobody has thought of, everything is looked at this often. */
    private static final int LOOK_ANYWAY = 40;

    private static final ClassValue<Boolean> TICKING_ITEMS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return !ClassInfo.declaredBy(type, Item.class, "inventoryTick", ItemStack.class, Level.class, Entity.class, int.class, boolean.class);
        }
    };

    /** Never 0. Everything below is true as long as this has not changed. */
    public int changes = 1;

    private int factsAt;
    private int facts;
    private int menuAt;
    private long loose;
    private int equipmentAt;
    private int equipmentSelected;
    private int handAt;
    private int handSelected;
    private int age;

    /** A list that counts when it is written. */
    public static final class Slots<E> extends NonNullList<E> {
        Baggage owner;

        private Slots(final List<E> list, final E defaultValue) {
            super(list, defaultValue);
        }

        @Override
        public E set(final int index, final E value) {
            final E previous = super.set(index, value);
            this.count();
            return previous;
        }

        @Override
        public void add(final int index, final E value) {
            super.add(index, value);
            this.count();
        }

        @Override
        public E remove(final int index) {
            final E previous = super.remove(index);
            this.count();
            return previous;
        }

        private void count() {
            if (this.owner != null) {
                this.owner.changed();
            }
        }
    }

    /** Null for a subclass of a plugin, which may keep its items anywhere. */
    public static Baggage of(final Inventory inventory) {
        return SWITCH.enabled() && inventory.getClass() == Inventory.class ? new Baggage() : null;
    }

    /** Like {@code NonNullList.withSize(size, ItemStack.EMPTY)}. */
    public static NonNullList<ItemStack> items(final Baggage baggage, final int size) {
        if (baggage == null) {
            return NonNullList.withSize(size, ItemStack.EMPTY);
        }
        final ItemStack[] items = new ItemStack[size];
        java.util.Arrays.fill(items, ItemStack.EMPTY);
        final Slots<ItemStack> slots = new Slots<>(java.util.Arrays.asList(items), ItemStack.EMPTY);
        slots.owner = baggage;
        return slots;
    }

    /** Like {@code NonNullList.create()}, for a menu that may belong to a baggage later. */
    public static <E> NonNullList<E> list() {
        return SWITCH.enabled() ? new Slots<>(new java.util.ArrayList<>(), null) : NonNullList.create();
    }

    /** Lets a list count for this object from now on. */
    public void own(final NonNullList<?> list) {
        if (list instanceof final Slots<?> slots) {
            slots.owner = this;
        }
    }

    private boolean owns(final NonNullList<?> list) {
        return list instanceof final Slots<?> slots && slots.owner == this;
    }

    public void changed() {
        if (++this.changes == 0) {
            this.changes = 1;
        }
    }

    /** From now on the stack tells when it changes. */
    private void claim(final ItemStack stack) {
        if (stack != ItemStack.EMPTY && !stack.weft$isClaimedBy(this)) {
            stack.weft$claim(this);
        }
    }

    // ---- facts

    /** False if the player certainly has nothing of that kind. */
    public static boolean mayHave(final Inventory inventory, final int fact) {
        final Baggage baggage = inventory.weft$baggage;
        if (baggage == null || !SWITCH.on()) {
            return true;
        }
        if (baggage.factsAt != baggage.changes || (baggage.facts & POPS) != 0) {
            baggage.look(inventory);
        }
        return (baggage.facts & fact) != 0;
    }

    /** As long as this number stays the same, so does the content of the inventory. 0: that is not known. */
    public static int stamp(final Inventory inventory) {
        final Baggage baggage = inventory.weft$baggage;
        if (baggage == null || !SWITCH.on()) {
            return 0;
        }
        if (baggage.factsAt != baggage.changes) {
            baggage.look(inventory);
        }
        return baggage.changes;
    }

    private void look(final Inventory inventory) {
        final int now = this.changes;
        int found = 0;
        for (final NonNullList<ItemStack> items : inventory.compartments) {
            for (int i = 0, size = items.size(); i < size; ++i) {
                final ItemStack stack = items.get(i);
                this.claim(stack);
                if (stack != ItemStack.EMPTY && !stack.isEmpty()) {
                    found |= factsOf(stack);
                }
            }
        }
        this.facts = found;
        this.factsAt = now;
    }

    private static int factsOf(final ItemStack stack) {
        int facts = 0;
        if (stack.get(DataComponents.MAP_ID) != null) {
            facts |= MAP;
        }
        if (stack.getPopTime() > 0) {
            facts |= TICKED | POPS;
        }
        final Item item = stack.getItem();
        if (item == null || TICKING_ITEMS.get(item.getClass())) {
            facts |= TICKED;
        }
        if (item == Items.TURTLE_HELMET) {
            facts |= TURTLE_HELMET;
        }
        final ItemEnchantments enchantments = stack.get(DataComponents.ENCHANTMENTS);
        if (enchantments != null && !enchantments.isEmpty()) {
            for (final Holder<Enchantment> enchantment : enchantments.keySet()) {
                if (enchantment.value().effects().has(EnchantmentEffectComponents.TICK)) {
                    facts |= ENCHANTED;
                }
            }
        }
        return facts;
    }

    /** Once per tick. */
    public void age() {
        if (++this.age >= LOOK_ANYWAY && !Weft.VERIFY) {
            this.age = 0;
            this.changed();
        }
    }

    // ---- the slots of the inventory menu

    /** Whether all slots are what the client and the listeners have seen, but for the {@link #loose} ones. */
    public boolean menuRests() {
        return this.menuAt == this.changes;
    }

    /**
     * Slots that have to be compared in every tick, one bit for each. The client has sent its own copy of the item, with
     * content that can be changed in place. If a plugin does so, only the server's item changes.
     */
    public long loose() {
        return this.loose;
    }

    /** Before the slots are compared. False if somebody could change one of them without this object noticing. */
    public boolean claim(final InventoryMenu menu, final Inventory inventory) {
        if (!this.owns(menu.slots) || !this.owns(menu.lastSlots) || !this.owns(menu.remoteSlots) || menu.slots.size() > Long.SIZE) {
            return false;
        }
        for (int i = 0, size = menu.slots.size(); i < size; ++i) {
            final Slot slot = menu.slots.get(i);
            final Container container = slot.container;
            if (container != inventory && container != menu.craftSlots && container != menu.resultSlots || !ClassInfo.isVanilla(slot.getClass())) {
                return false;
            }
            this.claim(slot.getItem());
        }
        return true;
    }

    /** After the slots were compared and nothing was different. */
    public void menuCompared(final InventoryMenu menu, final int changes) {
        if (this.changes != changes) {
            return;
        }
        long loose = 0L;
        for (int i = 0, size = menu.slots.size(); i < size; ++i) {
            final ItemStack stack = menu.slots.get(i).getItem();
            if (!stack.isEmpty() && !(isShared(stack, menu.lastSlots.get(i)) && isShared(stack, menu.remoteSlots.get(i)))) {
                loose |= 1L << i;
            }
        }
        this.loose = loose;
        this.menuAt = changes;
    }

    /** Whether equal stacks stay equal when somebody changes a component's value in place. */
    private static boolean isShared(final ItemStack stack, final ItemStack copy) {
        final Reference2ObjectMap<DataComponentType<?>, Optional<?>> patch = stack.weft$patch();
        final Reference2ObjectMap<DataComponentType<?>, Optional<?>> other = copy.weft$patch();
        if (patch == other) {
            return true;
        }
        for (final Reference2ObjectMap.Entry<DataComponentType<?>, Optional<?>> entry : patch.reference2ObjectEntrySet()) {
            final Optional<?> value = entry.getValue();
            final Optional<?> otherValue = other.get(entry.getKey());
            if (value.isPresent() && (otherValue == null || otherValue.isEmpty() || value.get() != otherValue.get() && !isImmutable(value.get()))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isImmutable(final Object value) {
        return value instanceof Number || value instanceof Boolean || value instanceof Enum<?> || value instanceof Unit || value instanceof ItemEnchantments;
    }

    // ---- the equipment and the main hand, which are compared with copies that the server made

    public boolean equipmentRests(final int selected) {
        return this.equipmentAt == this.changes && this.equipmentSelected == selected;
    }

    /** The equipment was compared and nothing was different. */
    public void equipmentCompared(final Inventory inventory) {
        mayHave(inventory, MAP); // claims the stacks
        this.equipmentAt = this.changes;
        this.equipmentSelected = inventory.selected;
    }

    /**
     * The equipment was compared and something was different, so what it is compared with has changed as well. That does
     * not need a change of the inventory: the player can select another slot for one tick.
     */
    public void equipmentChanged() {
        this.equipmentAt = 0;
    }

    /** See {@link #equipmentChanged}. */
    public void handChanged() {
        this.handAt = 0;
    }

    public boolean handRests(final int selected) {
        return this.handAt == this.changes && this.handSelected == selected;
    }

    public void handCompared(final Inventory inventory) {
        mayHave(inventory, MAP); // claims the stacks
        this.handAt = this.changes;
        this.handSelected = inventory.selected;
    }
}
