package weft.ai;

import com.google.common.collect.ImmutableList;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import weft.Verify;
import weft.Weft;

/** The memories a behaviour needs, tested all at once. */
public final class MemoryMask {

    private long known0;
    private long known1;
    private long present0;
    private long present1;
    private long absent0;
    private long absent1;
    /** Only for the verify mode; a villager has more than a hundred masks. */
    @Nullable
    private final List<Map.Entry<MemoryModuleType<?>, MemoryStatus>> conditions;

    /** Collects conditions that are tested one after another. */
    public static final class Builder {

        private final List<Map.Entry<MemoryModuleType<?>, MemoryStatus>> conditions = new ArrayList<>();

        public void add(final MemoryModuleType<?> type, final MemoryStatus status) {
            this.conditions.add(Map.entry(type, status));
        }

        /** Null if there is nothing to test. */
        @Nullable
        public MemoryMask build() {
            return this.conditions.isEmpty() ? null : of(this.conditions);
        }
    }

    private MemoryMask(final List<Map.Entry<MemoryModuleType<?>, MemoryStatus>> conditions) {
        this.conditions = conditions;
    }

    /** Null if a type has no bit. The conditions must not change afterwards. */
    @Nullable
    public static MemoryMask of(final Iterable<Map.Entry<MemoryModuleType<?>, MemoryStatus>> conditions) {
        final MemoryMask mask = new MemoryMask(Weft.VERIFY ? ImmutableList.copyOf(conditions) : null);
        for (final Map.Entry<MemoryModuleType<?>, MemoryStatus> condition : conditions) {
            final int index = condition.getKey().weft$index;
            if (index >= MemoryBits.TYPES) {
                return null;
            }
            final long low = index < 64 ? 1L << index : 0L;
            final long high = index < 64 ? 0L : 1L << index;
            mask.known0 |= low;
            mask.known1 |= high;
            if (condition.getValue() == MemoryStatus.VALUE_PRESENT) {
                mask.present0 |= low;
                mask.present1 |= high;
            } else if (condition.getValue() == MemoryStatus.VALUE_ABSENT) {
                mask.absent0 |= low;
                mask.absent1 |= high;
            }
        }
        return mask;
    }

    /** For {@link BrainPlan}: the memories that must be present, then those that must be absent. A type that the brain does not know matches nothing. */
    void write(final long[] out, final int at, final long known0, final long known1) {
        final boolean known = (this.known0 & ~known0 | this.known1 & ~known1) == 0L;
        out[at] = known ? this.present0 : -1L;
        out[at + 1] = known ? this.present1 : -1L;
        out[at + 2] = known ? this.absent0 : -1L;
        out[at + 3] = known ? this.absent1 : -1L;
    }

    /** Whether all conditions hold. The brain must have {@link Brain#weft$bits}. */
    public boolean test(final Brain<?> brain) {
        final MemoryBits bits = brain.weft$bits;
        final boolean holds = (this.known0 & ~bits.known0 | this.known1 & ~bits.known1 | this.present0 & ~bits.present0 | this.present1 & ~bits.present1
            | this.absent0 & bits.present0 | this.absent1 & bits.present1) == 0L;
        if (Weft.VERIFY) {
            boolean real = true;
            for (final Map.Entry<MemoryModuleType<?>, MemoryStatus> condition : this.conditions) {
                real &= brain.checkMemory(condition.getKey(), condition.getValue());
            }
            Verify.check("brain.masks", holds == real, this.conditions::toString);
        }
        return holds;
    }
}
