package weft.ai;

import java.util.Map;
import java.util.Optional;
import javax.annotation.Nullable;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.ExpirableValue;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import weft.Verify;

/**
 * Which memories a brain knows and which of them hold a value, one bit per memory type, for {@link MemoryMask}. The map in the
 * brain stays the truth, and the brain changes both together. Brains that know a type without a bit do without this.
 */
public final class MemoryBits {

    static final int TYPES = 128; // Minecraft 1.21.4 has about 100
    private static int created;
    private static final MemoryModuleType<?>[] BY_INDEX = new MemoryModuleType<?>[TYPES];
    /** Ticks after which the bits are made again. */
    private static final int MAX_AGE = 20;

    long known0;
    long known1;
    long present0;
    long present1;
    /** Values with a time limit. */
    private long limited0;
    private long limited1;
    private int age;

    private MemoryBits() {
    }

    /** The bit of a new memory type. */
    public static synchronized int nextIndex() {
        return created++;
    }

    public static synchronized int nextIndex(final MemoryModuleType<?> type) {
        final int index = nextIndex();
        if (index < TYPES) {
            BY_INDEX[index] = type;
        }
        return index;
    }

    /** Null if a type has no bit. */
    @Nullable
    public static MemoryBits of(final Map<MemoryModuleType<?>, Optional<? extends ExpirableValue<?>>> memories) {
        final MemoryBits bits = new MemoryBits();
        for (final Map.Entry<MemoryModuleType<?>, Optional<? extends ExpirableValue<?>>> entry : memories.entrySet()) {
            if (entry.getKey().weft$index >= TYPES) {
                return null;
            }
            bits.set(entry.getKey(), entry.getValue());
        }
        return bits;
    }

    /** Asked once per tick. */
    public boolean old() {
        return ++this.age >= MAX_AGE;
    }

    /** The brain knows the type and holds this value now. */
    public void set(final MemoryModuleType<?> type, final Optional<? extends ExpirableValue<?>> value) {
        final int index = type.weft$index;
        final long bit = 1L << index; // the shift uses the lowest 6 bits
        final long present = value.isPresent() ? bit : 0L;
        final long limited = value.isPresent() && value.get().canExpire() ? bit : 0L;
        if (index < 64) {
            this.known0 |= bit;
            this.present0 = this.present0 & ~bit | present;
            this.limited0 = this.limited0 & ~bit | limited;
        } else {
            this.known1 |= bit;
            this.present1 = this.present1 & ~bit | present;
            this.limited1 = this.limited1 & ~bit | limited;
        }
    }

    public void clearValues() {
        this.present0 = this.present1 = 0L;
        this.limited0 = this.limited1 = 0L;
    }

    /** {@code Brain.forgetOutdatedMemories}: only values with a time limit get older. */
    public void age(final Brain<?> brain, final Map<MemoryModuleType<?>, Optional<? extends ExpirableValue<?>>> memories) {
        for (long left = this.limited0; left != 0L; left &= left - 1L) {
            age(brain, memories, BY_INDEX[Long.numberOfTrailingZeros(left)]);
        }
        for (long left = this.limited1; left != 0L; left &= left - 1L) {
            age(brain, memories, BY_INDEX[64 + Long.numberOfTrailingZeros(left)]);
        }
    }

    private static void age(final Brain<?> brain, final Map<MemoryModuleType<?>, Optional<? extends ExpirableValue<?>>> memories, final MemoryModuleType<?> type) {
        final Optional<? extends ExpirableValue<?>> memory = memories.get(type);
        if (memory != null && memory.isPresent()) {
            final ExpirableValue<?> value = memory.get();
            if (value.hasExpired()) {
                brain.eraseMemory(type);
            }
            value.tick();
        }
    }

    public void verify(final Map<MemoryModuleType<?>, Optional<? extends ExpirableValue<?>>> memories) {
        final MemoryBits real = of(memories);
        Verify.check("brain.bits", real != null && real.known0 == this.known0 && real.known1 == this.known1 && real.present0 == this.present0
            && real.present1 == this.present1 && real.limited0 == this.limited0 && real.limited1 == this.limited1, memories::toString);
    }
}
