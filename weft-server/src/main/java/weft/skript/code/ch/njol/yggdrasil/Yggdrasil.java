package weft.skript.code.ch.njol.yggdrasil;

import java.util.List;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.PerClass;
import weft.skript.SkriptPatches;

public final class Yggdrasil {

    private List<ClassResolver> classResolvers;

    /** For classes that can be saved: how many resolvers there were when this was asked. */
    @Add
    private volatile PerClass weft$serializable;

    private native boolean weft$isSerializable(Class<?> type);

    /** Skript's answer creates an object of the class, or for a date an exception with its stack, three times per save. */
    @Replace
    public boolean isSerializable(final Class<?> type) {
        if (!SkriptPatches.SAVE.on()) {
            return this.weft$isSerializable(type);
        }
        PerClass known = this.weft$serializable;
        if (known == null) {
            this.weft$serializable = known = new PerClass();
        }
        final PerClass.Slot slot = known.get(type);
        final int resolvers = this.classResolvers.size();
        if (slot.value instanceof final Integer then && then == resolvers) {
            if (Weft.VERIFY) {
                Verify.check("skript.serializable", this.weft$isSerializable(type), type::getName);
            }
            return true;
        }
        final boolean result = this.weft$isSerializable(type);
        if (result) {
            slot.value = resolvers;
        }
        return result;
    }
}
