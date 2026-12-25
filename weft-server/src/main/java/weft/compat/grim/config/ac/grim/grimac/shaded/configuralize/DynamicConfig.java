package weft.compat.grim.config.ac.grim.grimac.shaded.configuralize;

import java.util.List;
import java.util.Map;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.compat.grim.Settings;
import weft.compat.grim.config.ac.grim.grimac.shaded.maps.weak.Dynamic;

public class DynamicConfig {

    private final Map<Source, Provider> sources = null;
    private final Map<String, Object> runtimeValues = null;

    @Add
    private volatile Settings weft$settings;

    public native Dynamic weft$dget(String key);

    @Replace
    public Dynamic dget(final String key) throws IllegalArgumentException {
        final Object known = this.weft$known(key);
        if (known == null) {
            return this.weft$ask(key);
        }
        if (Settings.CHECK) {
            this.weft$check(key, known);
        }
        if (known == Settings.NOTHING) {
            throw Settings.nothing(key);
        }
        return (Dynamic) known;
    }

    /** What was found for this key before, {@link Settings#NOTHING}, or null. */
    @Add
    private Object weft$known(final String key) {
        if (key == null || !Settings.SWITCH.on() || this.runtimeValues.containsKey(key)) {
            return null;
        }
        final Settings settings = this.weft$settings;
        return settings != null && this.weft$isOf(settings) ? settings.get(key) : null;
    }

    /** Whether the files are the same as when this was made: each time they are read, everything in them is made again. */
    @Add
    private boolean weft$isOf(final Settings settings) {
        int at = 0;
        for (final Provider provider : this.sources.values()) {
            if (!settings.has(at++, provider == null ? null : provider.getValues()) || !settings.has(at++, provider == null ? null : provider.getDefaults())) {
                return false;
            }
        }
        return settings.ends(at);
    }

    @Add
    private Dynamic weft$ask(final String key) {
        if (key == null || !Settings.SWITCH.on() || this.runtimeValues.containsKey(key)) {
            return this.weft$dget(key);
        }
        Settings settings = this.weft$settings;
        if (settings == null || !this.weft$isOf(settings)) {
            settings = new Settings(this.sources.size() * 2);
            for (final Provider provider : this.sources.values()) {
                settings.add(provider == null ? null : provider.getValues());
                settings.add(provider == null ? null : provider.getDefaults());
            }
            this.weft$settings = settings;
        }
        try {
            final Dynamic found = this.weft$dget(key);
            settings.put(key, found);
            return found;
        } catch (final IllegalArgumentException e) {
            settings.putNothing(key, e);
            throw e;
        }
    }

    @Add
    private void weft$check(final String key, final Object known) {
        Object now;
        try {
            now = this.weft$dget(key).asObject();
        } catch (final IllegalArgumentException e) {
            now = Settings.NOTHING;
        }
        Settings.check(key, known == Settings.NOTHING ? known : ((Dynamic) known).asObject(), now);
    }

    /** In place of an error that would be caught a moment later. */
    @Add
    private boolean weft$lacks(final String key) {
        final boolean lacks = this.weft$known(key) == Settings.NOTHING;
        if (lacks && Settings.CHECK) {
            this.weft$check(key, Settings.NOTHING);
        }
        return lacks;
    }

    public native <T> T weft$getElse(String key, T otherwise);

    @Replace
    public <T> T getElse(final String key, final T otherwise) {
        return this.weft$lacks(key) ? otherwise : this.weft$getElse(key, otherwise);
    }

    public native String weft$getStringElse(String key, String otherwise);

    @Replace
    public String getStringElse(final String key, final String otherwise) {
        return this.weft$lacks(key) ? otherwise : this.weft$getStringElse(key, otherwise);
    }

    public native List<String> weft$getStringListElse(String key, List<String> otherwise);

    @Replace
    public List<String> getStringListElse(final String key, final List<String> otherwise) {
        return this.weft$lacks(key) ? otherwise : this.weft$getStringListElse(key, otherwise);
    }

    public native boolean weft$getBooleanElse(String key, boolean otherwise);

    @Replace
    public boolean getBooleanElse(final String key, final boolean otherwise) {
        return this.weft$lacks(key) ? otherwise : this.weft$getBooleanElse(key, otherwise);
    }

    public native int weft$getIntElse(String key, int otherwise);

    @Replace
    public int getIntElse(final String key, final int otherwise) {
        return this.weft$lacks(key) ? otherwise : this.weft$getIntElse(key, otherwise);
    }

    public native long weft$getLongElse(String key, long otherwise);

    @Replace
    public long getLongElse(final String key, final long otherwise) {
        return this.weft$lacks(key) ? otherwise : this.weft$getLongElse(key, otherwise);
    }

    public native double weft$getDoubleElse(String key, double otherwise);

    @Replace
    public double getDoubleElse(final String key, final double otherwise) {
        return this.weft$lacks(key) ? otherwise : this.weft$getDoubleElse(key, otherwise);
    }
}
