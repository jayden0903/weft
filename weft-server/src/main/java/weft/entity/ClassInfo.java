package weft.entity;

import java.util.stream.Stream;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ambient.Bat;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

/**
 * What a fast path has to know about a class before it may skip a virtual call: plugins subclass server classes and
 * override their methods. {@code false} always means "use the original path". Entities keep theirs in
 * {@link Entity#weft$classInfo}.
 *
 * @param serverClass    the class is part of the server, see {@link #isVanilla}
 * @param plainDistance  {@code distanceToSqr(double, double, double)} is the one in {@link Entity}
 * @param plainPlayer    {@code plainDistance}, and {@code getVisibilityPercent} is the one in {@link LivingEntity}
 * @param plainInside    {@code onInsideBlock} is the one in {@link Entity}
 * @param pushable       {@code isCollidable} may be true: for living entities, boats and minecarts, not for bats and armor stands
 * @param plainMove      see {@link Rest#hasPlainMove}
 * @param plainTravel    see {@link Rest#hasPlainTravel}
 * @param standsOnFluids {@code canStandOnFluid} is not the one in {@link LivingEntity}, which says no
 */
public record ClassInfo(boolean serverClass, boolean plainDistance, boolean plainPlayer, boolean plainInside, boolean pushable, boolean plainMove, boolean plainTravel,
                        boolean standsOnFluids) {

    private static final ClassValue<ClassInfo> CACHE = new ClassValue<>() {
        @Override
        protected ClassInfo computeValue(final Class<?> type) {
            final boolean plainDistance = declaredBy(type, Entity.class, "distanceToSqr", double.class, double.class, double.class);
            return new ClassInfo(
                isVanilla(type),
                plainDistance,
                plainDistance && declaredBy(type, LivingEntity.class, "getVisibilityPercent", Entity.class),
                declaredBy(type, Entity.class, "onInsideBlock", BlockState.class),
                Stream.of(Entity.class, Bat.class, ArmorStand.class).noneMatch(never -> declaredBy(type, never, "isCollidable", boolean.class)),
                Rest.hasPlainMove(type),
                Rest.hasPlainTravel(type),
                LivingEntity.class.isAssignableFrom(type) && !declaredBy(type, LivingEntity.class, "canStandOnFluid", FluidState.class)
            );
        }
    };

    /** Any class, not only entities. Computed once per class. */
    public static ClassInfo of(final Class<?> type) {
        return CACHE.get(type);
    }

    /** Whether the class (also a lambda or an anonymous class) was loaded together with the server, not by a plugin. */
    public static boolean isVanilla(final Class<?> type) {
        return type.getClassLoader() == ClassInfo.class.getClassLoader();
    }

    /**
     * Whether calling {@code method(args)} on an instance of {@code type} runs the implementation in {@code owner}, a
     * superclass of {@code type} or {@code type} itself. Interface default methods are not found and give {@code false}.
     *
     * <p>This is reflection: ask once per class and keep the answer, in a {@link ClassValue} as here.</p>
     */
    public static boolean declaredBy(final Class<?> type, final Class<?> owner, final String method, final Class<?>... args) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                current.getDeclaredMethod(method, args);
                return current == owner;
            } catch (final NoSuchMethodException ignored) {
                // inherited, look further up
            } catch (final LinkageError missingClass) {
                return false; // a plugin class that mentions a class which is not installed
            }
        }
        return false;
    }
}
