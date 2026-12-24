package weft.skript.compile;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Set;
import weft.compat.ClassSum;

/** Classes of addons that somebody has read. They are known by their sums, like those of Skript. */
final class Addons {

    private static final String FASTBOARD = "com.shanebeestudios.skbee.elements.fastboard.expressions.ExprFastBoard";
    private static final String API = "com.shanebeestudios.skbee.api.";

    /** All of SkBee 3.16.1. */
    private static final Map<String, Set<String>> READ = Map.of(
        FASTBOARD + "Line", Set.of("594f5a272523ae12"),
        FASTBOARD + "Title", Set.of("aeaed3996ff550e0"),
        API + "fastboard.FastBoardManager", Set.of("dbd7b65bd30e3781"),
        API + "fastboard.FastBoardBase", Set.of("5d194175c6517977"),
        API + "fastboard.FastBoardAdventure", Set.of("18e1cf73b9954915"),
        API + "wrapper.ComponentWrapper", Set.of("2291d16bfeda8137"));

    private static final ClassValue<Boolean> KNOWN = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            final Set<String> sums = READ.get(type.getName());
            if (sums == null || type.getClassLoader() == null) {
                return false;
            }
            try (final InputStream in = type.getClassLoader().getResourceAsStream(type.getName().replace('.', '/') + ".class")) {
                return in != null && sums.contains(ClassSum.of(in.readAllBytes()));
            } catch (final IOException e) {
                return false;
            }
        }
    };

    private Addons() {
    }

    static boolean isRead(final Class<?> type) {
        return KNOWN.get(type);
    }

    /** Whether an expression asks for the parts that it is written with, and for no local variable besides. */
    static boolean asksOnlyItsParts(final Class<?> type) {
        return type.getName().startsWith(FASTBOARD) && isRead(type);
    }
}
