package weft.entity;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import weft.Switch;
import weft.Verify;

/**
 * Copies of values that every turn of an entity asks for, in fields of the entity itself. {@code SynchedEntityData} has an
 * object for every value behind an array, an {@code AttributeMap} finds them in a hash table. At the start of a tick none of
 * that is in the processor's cache, and a mob needs a dozen of them to find out that it is alive, does not sleep, does not
 * freeze and has no arrows in it.
 *
 * <p>{@code DataItem.setValue} reports every write to the entity. For attributes the {@code AttributeMap} counts its changes.</p>
 */
public final class DataMirror {

    public static final Switch SWITCH = Switch.of("datamirror", true);
    public static final Switch ATTRIBUTES = Switch.of("attributes", true);

    private DataMirror() {
    }

    /** To be called before a copy is used, only with {@link weft.Weft#VERIFY}. */
    public static <T> void verify(final SynchedEntityData data, final EntityDataAccessor<T> key, final T copy) {
        Verify.check("data", data.get(key).equals(copy), () -> key + " " + data.get(key) + " " + copy);
    }
}
