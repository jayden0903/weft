package weft.skript.code.ch.njol.skript.aliases;

import java.util.concurrent.CompletableFuture;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.AliasLoad;
import weft.skript.SkriptPatches;

public abstract class Aliases {

    private static native CompletableFuture<Boolean> weft$loadAsync();

    public static native void clear();

    @Replace
    public static CompletableFuture<Boolean> loadAsync() {
        if (!SkriptPatches.START.enabled()) {
            return weft$loadAsync();
        }
        final CompletableFuture<Boolean> loading = weft$load(AliasLoad.TRIES);
        AliasLoad.begins(loading);
        return loading;
    }

    /** What is left after a fault is the start of the list. Empties it and loads again, as {@code /skript reload aliases} does; the last fault is for Skript to report. */
    @Add
    private static CompletableFuture<Boolean> weft$load(final int tries) {
        final CompletableFuture<Boolean> loading = weft$loadAsync();
        return tries <= 1 ? loading : loading.exceptionallyCompose(fault -> {
            AliasLoad.failed(fault);
            clear();
            return weft$load(tries - 1);
        });
    }
}
