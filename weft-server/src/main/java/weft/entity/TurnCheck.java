package weft.entity;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import javax.annotation.Nullable;
import net.minecraft.core.Vec3i;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import weft.Verify;

/**
 * Compares a short turn of an entity with the one of the original code: all fields of the entity, its entity data and the random
 * numbers. Only used when {@link weft.Weft#VERIFY} is on.
 */
public final class TurnCheck {

    /** What the watchdog prints, and a block state that is looked up again when somebody asks. */
    private static final Set<String> IGNORED = Set.of("moveStartX", "moveStartY", "moveStartZ", "moveVector", "inBlockState");

    private static final ClassValue<Field[]> FIELDS = new ClassValue<>() {
        @Override
        protected Field[] computeValue(final Class<?> type) {
            final List<Field> fields = new ArrayList<>();
            for (Class<?> current = type; current != null; current = current.getSuperclass()) {
                for (final Field field : current.getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers()) && !field.getName().startsWith("weft$") && !IGNORED.contains(field.getName())) {
                        field.setAccessible(true);
                        fields.add(field);
                    }
                }
            }
            return fields.toArray(Field[]::new);
        }
    };
    private static final Field ITEMS;

    static {
        try {
            ITEMS = SynchedEntityData.class.getDeclaredField("itemsById");
            ITEMS.setAccessible(true);
        } catch (final NoSuchFieldException impossible) {
            throw new ExceptionInInitializerError(impossible);
        }
    }

    private record State(Object[] values, List<Object> data, @Nullable RandomState random) {
    }

    private TurnCheck() {
    }

    /** Runs the original turn, which must not change the entity. */
    public static void changesNothing(final String name, final Entity entity, final Runnable original) {
        compare(name, entity, () -> { }, original);
    }

    /** Runs both turns from the same state. The short one must not write anything but fields of the entity. */
    public static void compare(final String name, final Entity entity, final Runnable turn, final Runnable original) {
        final long since = ForeignDraws.now();
        final State before = read(entity);
        turn.run();
        final State expected = read(entity);
        write(entity, before);
        original.run();
        final String difference = difference(entity, expected, read(entity));
        ForeignDraws.check(since, name, difference == null, () -> entity + ": " + difference);
    }

    /**
     * The same for a turn that moves the entity, and that may refuse. Then nothing must have changed, and the original one is not run.
     *
     * @param turn returns false if it has done nothing
     * @return what {@code turn} has returned
     */
    public static boolean compareFlight(final String name, final Entity entity, final BooleanSupplier turn, final Runnable original) {
        final long since = ForeignDraws.now();
        final State before = read(entity);
        final Vec3 position = entity.position();
        final boolean done = turn.getAsBoolean();
        final State expected = read(entity);
        if (!done) {
            final String difference = difference(entity, before, expected);
            ForeignDraws.check(since, name + ".refused", difference == null, () -> entity + ": " + difference);
            return false;
        }
        entity.setPos(position.x, position.y, position.z); // also in the sections of the level
        write(entity, before);
        original.run();
        final String difference = difference(entity, expected, read(entity));
        ForeignDraws.check(since, name, difference == null, () -> entity + ": " + difference);
        return true;
    }

    private static State read(final Entity entity) {
        final Field[] fields = FIELDS.get(entity.getClass());
        final Object[] values = new Object[fields.length];
        final List<Object> data = new ArrayList<>();
        try {
            for (int i = 0; i < fields.length; ++i) {
                values[i] = copy(fields[i].get(entity));
            }
            for (final Object item : (Object[]) ITEMS.get(entity.getEntityData())) {
                data.add(((SynchedEntityData.DataItem<?>) item).getValue());
            }
        } catch (final IllegalAccessException impossible) {
            throw new AssertionError(impossible);
        }
        return new State(values, data, entity.weft$randomState());
    }

    private static Object copy(final Object value) {
        return value instanceof final Map<?, ?> map ? new HashMap<>(map) : value instanceof final Set<?> set ? new HashSet<>(set)
            : value instanceof final ArrayList<?> list ? new ArrayList<>(list) : value;
    }

    /** Only what a short turn may write: fields with a value, not the content of objects. */
    private static void write(final Entity entity, final State state) {
        final Field[] fields = FIELDS.get(entity.getClass());
        try {
            for (int i = 0; i < fields.length; ++i) {
                if (!Modifier.isFinal(fields[i].getModifiers()) && !isSame(fields[i], state.values[i], copy(fields[i].get(entity)))) {
                    fields[i].set(entity, state.values[i]);
                }
            }
        } catch (final IllegalAccessException impossible) {
            throw new AssertionError(impossible);
        }
        if (state.random != null) {
            entity.weft$restoreRandom(state.random);
        }
    }

    private static boolean isSame(final Field field, @Nullable final Object a, @Nullable final Object b) {
        return a == b || a != null && (field.getType().isPrimitive() || a instanceof Vec3 || a instanceof AABB || a instanceof Vec3i || a instanceof ChunkPos || a instanceof Optional
            || a instanceof Map || a instanceof Set || a instanceof ArrayList) && a.equals(b);
    }

    @Nullable
    private static String difference(final Entity entity, final State expected, final State actual) {
        final Field[] fields = FIELDS.get(entity.getClass());
        final StringBuilder out = new StringBuilder();
        for (int i = 0; i < fields.length; ++i) {
            if (!isSame(fields[i], expected.values[i], actual.values[i])) {
                out.append(fields[i].getName()).append(' ').append(expected.values[i]).append(" but ").append(actual.values[i]).append(", ");
            }
        }
        if (!expected.data.equals(actual.data)) {
            out.append("data ").append(expected.data).append(" but ").append(actual.data).append(", ");
        }
        if (expected.random != null && !expected.random.isSame(actual.random)) {
            out.append("random numbers");
        }
        return out.isEmpty() ? null : out.toString();
    }
}
