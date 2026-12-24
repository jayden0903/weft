package weft.lane;

import weft.area.Areas;

/**
 * Blocks, fluids and items whose class comes from a plugin. What they do when they tick, are walked on, or something changes beside them is code of that plugin: the main thread runs it, with the
 * area of the caller at rest. What they are only asked (shapes, whether something may stand on them) stays where it is.
 */
public final class PluginBlocks {

    /** Whether there is any. Written while they are made, which is before the first tick or on the main thread between two ticks. */
    public static boolean any;

    private PluginBlocks() {
    }

    /** From the constructors of the three. */
    public static void made(final Object thing) {
        if (!any && PluginTurns.isOfPlugin(thing.getClass())) {
            any = true;
        }
    }

    /** Whether the calling thread has to leave this to the main thread. Ask {@link #any} first. */
    public static boolean isCall(final Object thing) {
        return Areas.isAsking() && PluginTurns.isOfPlugin(thing.getClass()) && Lane.isCall();
    }
}
