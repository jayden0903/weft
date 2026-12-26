package weft.entity;

import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import net.minecraft.advancements.CriterionTrigger;
import net.minecraft.advancements.critereon.InventoryChangeTrigger;
import net.minecraft.advancements.critereon.ItemPredicate;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import weft.Switch;
import weft.Verify;
import weft.net.RegistryCache;

/**
 * Which advancement criteria a change of an item in an inventory can fulfil at all. Nearly every recipe has a criterion
 * for having one certain item, and Paper asks all of them, more than a thousand, for every change of a slot. All players
 * have the same criteria, so one table is enough for the whole server. {@link Listeners} belong to the area of their player.
 */
public final class ItemCriteria {

    public static final Switch SWITCH = Switch.of("itemcriteria", true);
    /** For a criterion with several items: looks for one after the other and stops at the first that is missing, instead of asking all of them about every slot. */
    public static final Switch SEVERAL = Switch.of("itemcriteria.several", true);

    /** The last one made. It is replaced by a larger copy if a player has criteria that are not in it, so whoever has one can read it. */
    private static volatile Table table = new Table(-1);

    private ItemCriteria() {
    }

    /** Not changed any more once others can see it. */
    private static final class Table {

        /** {@link RegistryCache#version}: the items of a tag. */
        private final int registries;
        /** The criteria that need exactly one kind of item, by this item. */
        private final Reference2ObjectOpenHashMap<Item, List<InventoryChangeTrigger.TriggerInstance>> byItem = new Reference2ObjectOpenHashMap<>();
        /** One predicate that names no item. */
        private final List<InventoryChangeTrigger.TriggerInstance> anyItem = new ArrayList<>();
        /** All others. They may match without looking at the changed item. */
        private final List<InventoryChangeTrigger.TriggerInstance> always = new ArrayList<>();
        private final ReferenceOpenHashSet<InventoryChangeTrigger.TriggerInstance> known = new ReferenceOpenHashSet<>();

        private Table(final int registries) {
            this.registries = registries;
        }

        private Table copy() {
            final Table copy = new Table(this.registries);
            this.byItem.reference2ObjectEntrySet().fastForEach(entry -> copy.byItem.put(entry.getKey(), new ArrayList<>(entry.getValue())));
            copy.anyItem.addAll(this.anyItem);
            copy.always.addAll(this.always);
            copy.known.addAll(this.known);
            return copy;
        }

        private void index(final InventoryChangeTrigger.TriggerInstance instance) {
            if (!this.known.add(instance)) {
                return;
            }
            final List<ItemPredicate> predicates = instance.items();
            if (predicates.size() != 1) {
                this.always.add(instance);
                return;
            }
            final Optional<HolderSet<Item>> items = predicates.get(0).items();
            if (items.isEmpty()) {
                this.anyItem.add(instance);
                return;
            }
            final List<Holder<Item>> holders;
            try {
                holders = items.get().stream().toList();
            } catch (final IllegalStateException e) { // a tag without contents
                this.anyItem.add(instance);
                return;
            }
            for (final Holder<Item> holder : new HashSet<>(holders)) {
                this.byItem.computeIfAbsent(holder.value(), item -> new ArrayList<>(2)).add(instance);
            }
        }
    }

    /** A table with all of these criteria. */
    private static synchronized Table tableFor(final int registries, final Listeners listeners) {
        Table table = ItemCriteria.table;
        boolean own = false;
        if (table.registries != registries) {
            table = new Table(registries);
            own = true;
        }
        for (final CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance> listener : listeners) {
            if (!table.known.contains(listener.trigger())) {
                if (!own) {
                    table = table.copy();
                    own = true;
                }
                table.index(listener.trigger());
            }
        }
        if (own) {
            ItemCriteria.table = table;
        }
        return table;
    }

    /** The criteria that a player still has to fulfil. */
    public static final class Listeners extends HashSet<CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance>> {

        /** Null: has to be built again. */
        private Reference2ObjectOpenHashMap<InventoryChangeTrigger.TriggerInstance, CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance>> byInstance;
        /** Has everything that is in {@link #byInstance}. */
        private Table table;

        @Override
        public boolean add(final CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance> listener) {
            this.byInstance = null;
            return super.add(listener);
        }

        @Override
        public boolean remove(final Object listener) {
            final boolean removed = super.remove(listener);
            if (removed && this.byInstance != null && this.byInstance.remove(((CriterionTrigger.Listener<?>) listener).trigger()) == null) {
                this.byInstance = null; // the one that was in here is equal, but its trigger is another object
            }
            return removed;
        }

        @Override
        public void clear() {
            this.byInstance = null;
            super.clear();
        }

        @Override
        public Iterator<CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance>> iterator() {
            final Iterator<CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance>> iterator = super.iterator();
            return new Iterator<>() {
                @Override
                public boolean hasNext() {
                    return iterator.hasNext();
                }

                @Override
                public CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance> next() {
                    return iterator.next();
                }

                @Override
                public void remove() {
                    Listeners.this.byInstance = null;
                    iterator.remove();
                }
            };
        }

        private boolean build() {
            final int registries = RegistryCache.version();
            if (this.byInstance != null && this.table.registries == registries) {
                return true;
            }
            this.table = tableFor(registries, this);
            this.byInstance = new Reference2ObjectOpenHashMap<>(this.size());
            for (final CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance> listener : this) {
                this.byInstance.put(listener.trigger(), listener);
            }
            if (this.byInstance.size() != this.size()) { // two advancements share an object
                this.byInstance = null;
                return false;
            }
            return true;
        }

        /**
         * Those that may match, in any order.
         *
         * @return null if all of them have to be asked
         */
        public List<CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance>> candidates(final ItemStack stack) {
            if (!this.build()) {
                return null;
            }
            List<CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance>> candidates = this.collect(this.table.always, List.of());
            if (!stack.isEmpty()) {
                candidates = this.collect(this.table.anyItem, candidates);
                candidates = this.collect(this.table.byItem.getOrDefault(stack.getItem(), List.of()), candidates);
            }
            return candidates;
        }

        private List<CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance>> collect(
            final List<InventoryChangeTrigger.TriggerInstance> from, List<CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance>> to
        ) {
            for (int i = 0, len = from.size(); i < len; ++i) {
                final CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance> listener = this.byInstance.get(from.get(i));
                if (listener != null) { // the player has not fulfilled it yet
                    if (to.isEmpty()) {
                        to = new ArrayList<>();
                    }
                    to.add(listener);
                }
            }
            return to;
        }

        /** Those of the candidates that do match, in the order in which all listeners would be asked. */
        public List<CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance>> matching(
            final List<CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance>> candidates, final Predicate<InventoryChangeTrigger.TriggerInstance> test
        ) {
            final List<CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance>> matching = new ArrayList<>(candidates.size());
            for (final CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance> listener : candidates) {
                if (test.test(listener.trigger())) {
                    matching.add(listener);
                }
            }
            if (matching.size() > 1) {
                final ReferenceOpenHashSet<Object> found = new ReferenceOpenHashSet<>(matching);
                matching.clear();
                for (final CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance> listener : this) {
                    if (found.contains(listener)) {
                        matching.add(listener);
                    }
                }
            }
            return matching;
        }

        /** Verify mode: whether asking all listeners gives the same ones. */
        public void verify(final List<CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance>> found, final Predicate<InventoryChangeTrigger.TriggerInstance> test) {
            final List<Object> expected = new ArrayList<>();
            for (final CriterionTrigger.Listener<InventoryChangeTrigger.TriggerInstance> listener : this) {
                if (test.test(listener.trigger())) {
                    expected.add(listener);
                }
            }
            Verify.check(expected.isEmpty() ? "itemcriteria.none" : "itemcriteria.some", expected.equals(found), () -> found + " instead of " + expected);
        }
    }
}
