package weft.player;

import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import net.minecraft.core.Holder;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.Unit;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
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
import weft.Verify;
import weft.Weft;
import weft.entity.ClassInfo;

/**
 * Whether anything has changed in what a player carries. In every tick a player compares 46 slots with what the client has
 * and with what it was, looks for maps, for items that want to be ticked, for enchantments that work all the time, and
 * compares the equipment. Nearly always, nothing has happened to any of it.
 *
 * <p>{@link #changes} counts whatever could give another result: a slot that is written, and any change of a stack that
 * a {@link Place} has {@link #claim claimed}. A stack tells only the one who claimed it last, and that one tells the one
 * before, so a stack in two slots makes both of them look every time.</p>
 *
 * <p>In a fight a hit wears out four pieces of armor and a weapon, and a bite takes one from a stack. So each slot has marks of its
 * own, and with {@link #SLOTS} the others are not looked at. A mark is set by whoever touches the slot and taken away by the one who
 * looks, before he looks.</p>
 *
 * <p>One thread at a time, the one that ticks the player.</p>
 */
public final class Baggage {

    public static final Switch SWITCH = Switch.of("baggage", true);
    /** Looks only at the slots that were touched, not at all of them if one was. */
    public static final Switch SLOTS = Switch.of("baggage.slots", true, SWITCH);

    // what the player may have
    public static final int MAP = 1;
    /** Something with an {@code inventoryTick}, or something that was just picked up. */
    public static final int TICKED = 2;
    /** Something with an enchantment that works all the time. */
    public static final int ENCHANTED = 4;
    public static final int TURTLE_HELMET = 8;
    public static final int OCCUPIED = 16;
    /** A stack to which nothing can be added. */
    public static final int FULL = 32;

    /**
     * The slots by their number in the inventory menu: 0 result, 1 to 4 crafting, 5 to 8 armor from the head down, 9 to 35 main, 36 to 44 hotbar,
     * 45 the other hand. The inventory begins with {@link #WORN_FROM}.
     */
    public static final int PLACES = 46;
    private static final int WORN_FROM = 5;
    private static final int HOTBAR = 36;
    private static final int OTHER_HAND = 45;

    // where the slots of each list are in the menu
    public static final int[] MAIN = IntStream.range(0, 36).map(slot -> slot < 9 ? HOTBAR + slot : slot).toArray();
    public static final int[] ARMOR = {8, 7, 6, 5};
    public static final int[] OFFHAND = {OTHER_HAND};
    public static final int[] GRID = {1, 2, 3, 4};
    public static final int[] RESULT = {0};

    // who looks at slots: where his marks begin
    private static final int BY_FACTS = 0;
    private static final int BY_MENU = PLACES;
    private static final int BY_EQUIPMENT = PLACES * 2;
    private static final int BY_HAND = PLACES * 3;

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

    /** Not 0: somebody has touched the slot since. Bytes and not bits: a plugin that changes an item from a thread of its own does not take away the mark of another slot. */
    private final byte[] marks = new byte[PLACES * 4];
    private final Place[] places = new Place[PLACES];

    private int factsAt;
    private int facts;
    private final byte[] factsOf = new byte[PLACES];
    private long menuAt;
    private long loose;
    /** How often somebody has written what the client or the listeners have seen. */
    private int written;
    /** Whether the slots of the menu are the usual ones, see {@link #knows}. 0: nobody has looked. */
    private byte usual;
    private int equipmentAt;
    private int equipmentLook;
    private boolean equipmentOpen;
    private boolean equipmentTwice;
    private int equipmentSelected;
    private int handAt;
    private int handSelected;
    private int age;

    private Baggage() {
        for (int place = 0; place < PLACES; ++place) {
            this.places[place] = new Place(place);
        }
        Arrays.fill(this.marks, (byte) 1);
    }

    /** One slot, for the stack in it. */
    public final class Place {

        private final int number;

        private Place(final int number) {
            this.number = number;
        }

        /** The stack has changed. */
        public void changed() {
            Baggage.this.touched(this.number);
        }
    }

    /** A list that tells when it is written. */
    public static final class Slots<E> extends NonNullList<E> {
        Baggage owner;
        /** Of the things that are in the slots. Null for a list of the menu, there they have the same numbers. */
        private final int[] places;
        /** The slots of the menu themselves. */
        private boolean isLayout;

        private Slots(final List<E> list, final E defaultValue, final int[] places) {
            super(list, defaultValue);
            this.places = places;
        }

        @Override
        public E set(final int index, final E value) {
            final E previous = super.set(index, value);
            if (this.owner == null) {
                return previous;
            }
            if (this.places == null) {
                if (this.isLayout) {
                    this.owner.rearranged();
                } else {
                    this.owner.written(index);
                }
            } else if (previous != value) {
                if (previous instanceof final ItemStack stack) {
                    stack.weft$release(this.owner.places[this.places[index]]);
                }
                this.owner.touched(this.places[index]);
            }
            return previous;
        }

        @Override
        public void add(final int index, final E value) {
            super.add(index, value);
            if (this.owner != null) {
                this.owner.rearranged();
            }
        }

        @Override
        public E remove(final int index) {
            final E previous = super.remove(index);
            if (this.owner != null) {
                this.owner.rearranged();
            }
            return previous;
        }
    }

    /** Null for a subclass of a plugin, which may keep its items anywhere. */
    public static Baggage of(final Inventory inventory) {
        return SWITCH.enabled() && inventory.getClass() == Inventory.class ? new Baggage() : null;
    }

    /** Like {@code NonNullList.withSize(places.length, ItemStack.EMPTY)}. */
    public static NonNullList<ItemStack> items(final Baggage baggage, final int[] places) {
        if (baggage == null) {
            return NonNullList.withSize(places.length, ItemStack.EMPTY);
        }
        final ItemStack[] items = new ItemStack[places.length];
        Arrays.fill(items, ItemStack.EMPTY);
        final Slots<ItemStack> slots = new Slots<>(Arrays.asList(items), ItemStack.EMPTY, places);
        slots.owner = baggage;
        return slots;
    }

    /** Like {@code NonNullList.create()}, for a menu that may belong to a baggage later. */
    public static <E> NonNullList<E> list() {
        return SWITCH.enabled() ? new Slots<>(new java.util.ArrayList<>(), null, null) : NonNullList.create();
    }

    /** Lets a list of the menu count for this object from now on. */
    public void own(final NonNullList<?> list, final boolean isLayout) {
        if (list instanceof final Slots<?> slots) {
            slots.owner = this;
            slots.isLayout = isLayout;
        }
    }

    private boolean owns(final NonNullList<?> list) {
        return list instanceof final Slots<?> slots && slots.owner == this;
    }

    /** Anything may have changed. */
    public void changed() {
        Arrays.fill(this.marks, (byte) 1);
        this.count();
    }

    private void touched(final int place) {
        final byte[] marks = this.marks;
        marks[BY_FACTS + place] = 1;
        marks[BY_MENU + place] = 1;
        marks[BY_EQUIPMENT + place] = 1;
        marks[BY_HAND + place] = 1;
        this.count();
    }

    private void count() {
        if (++this.changes == 0) {
            this.changes = 1;
        }
    }

    /** Somebody has written what the client or the listeners have seen of this slot. */
    private void written(final int place) {
        if (place < PLACES) {
            this.marks[BY_MENU + place] = 1;
        }
        ++this.written;
    }

    /** The menu has other slots. */
    private void rearranged() {
        this.usual = 0;
        this.changed();
    }

    /** From now on the stack tells when it changes. */
    private void claim(final ItemStack stack, final int place) {
        if (stack != ItemStack.EMPTY && !stack.weft$isClaimedBy(this.places[place])) {
            stack.weft$claim(this.places[place]);
        }
    }

    /** Verify mode: whether a change of the stack would be noticed. */
    public boolean hears(final ItemStack stack, final int place) {
        return stack == ItemStack.EMPTY || stack.weft$isClaimedBy(this.places[place]);
    }

    /** What is in a slot of the inventory, by its place. */
    private static ItemStack stack(final Inventory inventory, final int place) {
        return place < 9 ? inventory.armor.get(8 - place) : place < OTHER_HAND ? inventory.items.get(place < HOTBAR ? place : place - HOTBAR) : inventory.offhand.get(0);
    }

    /** The number that a slot of the menu has in its container. */
    private static int slotOf(final int place) {
        return place < WORN_FROM ? Math.max(place - 1, 0) : place < 9 ? 44 - place : place < HOTBAR ? place : place < OTHER_HAND ? place - HOTBAR : Inventory.SLOT_OFFHAND;
    }

    // ---- facts

    /** False if the player certainly has nothing of that kind. */
    public static boolean mayHave(final Inventory inventory, final int fact) {
        final Baggage baggage = inventory.weft$baggage;
        if (baggage == null || !SWITCH.on()) {
            return true;
        }
        if (baggage.factsAt != baggage.changes) {
            baggage.look(inventory);
        }
        return (baggage.facts & fact) != 0;
    }

    /** How many slots have something of that kind. */
    public int count(final Inventory inventory, final int fact) {
        if (this.factsAt != this.changes) {
            this.look(inventory);
        }
        int count = 0;
        for (int place = WORN_FROM; place < PLACES; ++place) {
            count += (this.factsOf[place] & fact) != 0 ? 1 : 0;
        }
        return count;
    }

    /** Whether what is in this slot of the inventory certainly wants no {@code inventoryTick}. Another one may have touched it a moment ago. */
    public boolean isStill(final int slot) {
        final int place = slot < 36 ? MAIN[slot] : slot < Inventory.SLOT_OFFHAND ? 44 - slot : OTHER_HAND;
        return SLOTS.on() && this.marks[BY_FACTS + place] == 0 && (this.factsOf[place] & TICKED) == 0;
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
        final boolean all = !SLOTS.on();
        int found = 0;
        for (int place = WORN_FROM; place < PLACES; ++place) {
            if (all || this.marks[BY_FACTS + place] != 0) {
                this.marks[BY_FACTS + place] = 0;
                final ItemStack stack = stack(inventory, place);
                this.claim(stack, place);
                this.factsOf[place] = (byte) factsOf(stack);
            }
            found |= this.factsOf[place];
        }
        this.facts = found;
        this.factsAt = now;
    }

    private static int factsOf(final ItemStack stack) {
        if (stack == ItemStack.EMPTY || stack.isEmpty()) {
            return 0;
        }
        int facts = stack.getCount() >= stack.getMaxStackSize() ? OCCUPIED | FULL : OCCUPIED;
        if (stack.get(DataComponents.MAP_ID) != null) {
            facts |= MAP;
        }
        if (stack.getPopTime() > 0) { // the stack tells when that is over
            facts |= TICKED;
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
    public void age(final Inventory inventory) {
        if (Weft.VERIFY) {
            for (int place = WORN_FROM; place < PLACES; ++place) {
                if (this.marks[BY_FACTS + place] == 0) {
                    final ItemStack stack = stack(inventory, place);
                    final int at = place;
                    Verify.check("baggage.facts", this.hears(stack, place) && this.factsOf[place] == factsOf(stack), () -> inventory.player + " " + at + " " + stack);
                }
            }
        } else if (++this.age >= LOOK_ANYWAY) {
            this.age = 0;
            this.changed();
        }
    }

    // ---- the slots of the inventory menu

    /** Whether all slots are what the client and the listeners have seen, but for the {@link #loose} ones. */
    public boolean menuRests() {
        return this.menuAt == this.menuStamp();
    }

    /** Changes with everything that the slots of the menu are compared with. Never 0. */
    public long menuStamp() {
        return (long) this.changes << 32 | this.written & 0xFFFFFFFFL;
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
            this.claim(slot.getItem(), Math.min(i, OTHER_HAND));
        }
        return true;
    }

    /** After the slots were compared and nothing was different. */
    public void menuCompared(final InventoryMenu menu, final long stamp) {
        if (this.menuStamp() != stamp) {
            return;
        }
        long loose = 0L;
        for (int i = 0, size = menu.slots.size(); i < size; ++i) {
            if (isLoose(menu, i, menu.slots.get(i).getItem())) {
                loose |= 1L << i;
            }
        }
        this.loose = loose;
        this.menuAt = stamp;
    }

    /** Whether the slots of the menu can be compared one by one, because each of them shows the place that has its number. */
    public boolean knows(final InventoryMenu menu, final Inventory inventory) {
        if (!this.owns(menu.slots) || !this.owns(menu.lastSlots) || !this.owns(menu.remoteSlots)) { // a plugin has put its own list there
            return false;
        }
        if (this.usual == 0) {
            this.usual = (byte) (isUsual(menu, inventory) ? 1 : 2);
        }
        return this.usual == 1;
    }

    private static boolean isUsual(final InventoryMenu menu, final Inventory inventory) {
        if (menu.slots.size() != PLACES || menu.lastSlots.size() != PLACES || menu.remoteSlots.size() != PLACES) {
            return false;
        }
        for (int place = 0; place < PLACES; ++place) {
            final Slot slot = menu.slots.get(place);
            final Container container = place == 0 ? menu.resultSlots : place < WORN_FROM ? menu.craftSlots : inventory;
            if (slot.container != container || slot.slot != slotOf(place) || !ClassInfo.isVanilla(slot.getClass())) {
                return false;
            }
        }
        return true;
    }

    /** The first slot from this one on that has to be compared, {@link #PLACES} for none. */
    public int nextTouched(final int from) {
        int place = from;
        while (place < PLACES && !this.isTouched(place)) {
            ++place;
        }
        return place;
    }

    public boolean isTouched(final int place) {
        return this.marks[BY_MENU + place] != 0 || (this.loose >> place & 1L) != 0L;
    }

    /** Somebody compares this slot of the menu now. */
    public ItemStack look(final InventoryMenu menu, final int place) {
        this.marks[BY_MENU + place] = 0;
        final ItemStack stack = menu.slots.get(place).getItem();
        this.claim(stack, place);
        return stack;
    }

    /** It was the same. If it was not, the lists have told about it, and it is compared once more. */
    public void compared(final InventoryMenu menu, final int place, final ItemStack stack) {
        final long bit = 1L << place;
        this.loose = isLoose(menu, place, stack) ? this.loose | bit : this.loose & ~bit;
    }

    /** All that was touched before this stamp has been compared. */
    public void menuDone(final long stamp) {
        this.menuAt = stamp;
    }

    private static boolean isLoose(final InventoryMenu menu, final int place, final ItemStack stack) {
        return !stack.isEmpty() && !(isShared(stack, menu.lastSlots.get(place)) && isShared(stack, menu.remoteSlots.get(place)));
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
        this.equipmentSelected = -1; // the mark of the slot that was selected before says nothing about the new copy
    }

    /** With {@link #SLOTS}: somebody is about to compare the equipment, slot by slot. */
    public void equipmentBegin() {
        if (this.equipmentOpen) { // a listener asks for it once more, or the last time ended with an exception
            this.lookAtEquipmentAgain();
            this.equipmentTwice = true;
        }
        this.equipmentOpen = true;
        this.equipmentLook = this.changes;
    }

    /** Whether this one is still what it was compared with. If not, the caller compares it now and keeps a copy of what he finds. */
    public boolean equipmentRests(final Inventory inventory, final EquipmentSlot slot) {
        final int place;
        switch (slot) {
            case MAINHAND -> {
                final int selected = inventory.selected;
                final boolean same = this.equipmentSelected == selected;
                this.equipmentSelected = selected;
                if (!Inventory.isHotbarSlot(selected)) {
                    return false;
                }
                place = HOTBAR + selected;
                if (!same) {
                    this.marks[BY_EQUIPMENT + place] = 1;
                }
            }
            case OFFHAND -> place = OTHER_HAND;
            case HEAD, CHEST, LEGS, FEET -> place = ARMOR[slot.getIndex()];
            default -> {
                return true; // players have no such slot
            }
        }
        if (this.marks[BY_EQUIPMENT + place] == 0) {
            return true;
        }
        this.marks[BY_EQUIPMENT + place] = 0;
        this.claim(stack(inventory, place), place);
        return false;
    }

    /** All of it was compared, and copies were made of what was different. */
    public void equipmentDone() {
        if (this.equipmentTwice || !this.equipmentOpen) { // the outer one keeps copies of what he found before the inner one looked
            this.lookAtEquipmentAgain();
        } else {
            this.equipmentAt = this.equipmentLook;
        }
        this.equipmentOpen = this.equipmentTwice = false;
    }

    private void lookAtEquipmentAgain() {
        Arrays.fill(this.marks, BY_EQUIPMENT, BY_EQUIPMENT + PLACES, (byte) 1);
        this.equipmentAt = 0;
    }

    /** See {@link #equipmentChanged}. */
    public void handChanged() {
        this.handAt = 0;
        this.handSelected = -1;
    }

    public boolean handRests(final int selected) {
        if (this.handSelected != selected) {
            return false;
        }
        if (this.handAt != this.changes) {
            if (!SLOTS.on() || !Inventory.isHotbarSlot(selected) || this.marks[BY_HAND + HOTBAR + selected] != 0) {
                return false;
            }
            this.handAt = this.changes;
        }
        return true;
    }

    /** With {@link #SLOTS}: the caller compares the main hand now and keeps a copy of what he finds. */
    public void handLook(final Inventory inventory) {
        this.handAt = this.changes;
        this.handSelected = inventory.selected;
        if (Inventory.isHotbarSlot(inventory.selected)) {
            final int place = HOTBAR + inventory.selected;
            this.marks[BY_HAND + place] = 0;
            this.claim(stack(inventory, place), place);
        }
    }

    public void handCompared(final Inventory inventory) {
        mayHave(inventory, MAP); // claims the stacks
        this.handAt = this.changes;
        this.handSelected = inventory.selected;
    }
}
