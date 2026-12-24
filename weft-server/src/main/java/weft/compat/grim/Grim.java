package weft.compat.grim;

import weft.Switch;

/** What the parts for GrimAC have in common. */
public final class Grim {

    /** For all of them: without this no class of GrimAC changes. */
    public static final Switch ON = Switch.of("grim", true);

    private Grim() {
    }

    /** The switch of one part, {@code -Dweft.grim.<name>=false}. */
    static Switch part(final String name) {
        final Switch own = Switch.of("grim." + name, true);
        return ON.enabled() ? own : new Switch(own.name(), false, own.tested());
    }
}
