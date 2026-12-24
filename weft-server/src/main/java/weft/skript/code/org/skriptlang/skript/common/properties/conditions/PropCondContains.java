package weft.skript.code.org.skriptlang.skript.common.properties.conditions;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.lang.util.SimpleExpression;
import weft.skript.code.org.skriptlang.skript.lang.properties.PropertyMap;
import weft.skript.code.org.skriptlang.skript.lang.properties.handlers.ContainsHandler;

public class PropCondContains {

    private PropertyMap<ContainsHandler<?, ?>> properties;
    boolean allowDirectCheck;

    /** The classes that have something in them, and the map they are from. It does not change after the script was read. */
    @Add
    private Map.Entry<Object, Class<?>[]> weft$types;

    public native boolean isNegated();

    private native Object convert(Object input, Class<?>... targets);

    private native boolean checkDirect(Object[] haystacks, Object[] needles, boolean needlesAnd);

    private native boolean weft$checkContainment(Object[] haystacks, boolean haystackAnd, Object[] needles, boolean needlesAnd);

    @Replace
    @SuppressWarnings("unchecked")
    private boolean checkContainment(final Object[] haystacks, final boolean haystackAnd, final Object[] needles, final boolean needlesAnd) {
        if (!SkriptPatches.TEXT.on()) {
            return this.weft$checkContainment(haystacks, haystackAnd, needles, needlesAnd);
        }
        final PropertyMap<ContainsHandler<?, ?>> properties = this.properties;
        Map.Entry<Object, Class<?>[]> types = this.weft$types;
        if (types == null || types.getKey() != properties) {
            final List<Class<?>> found = new ArrayList<>();
            for (final Map.Entry<Class<?>, ?> entry : ((Map<Class<?>, ?>) (Object) properties).entrySet()) {
                if (entry.getValue() != null) {
                    found.add(entry.getKey());
                }
            }
            this.weft$types = types = Map.entry(properties, found.toArray(new Class<?>[0]));
        }
        final Object[] converted = new Object[haystacks.length];
        for (int i = 0; i < haystacks.length; ++i) {
            converted[i] = this.convert(haystacks[i], types.getValue());
            if (converted[i] == null) {
                return this.allowDirectCheck ? this.checkDirect(haystacks, needles, needlesAnd) : this.isNegated();
            }
        }
        return SimpleExpression.check(converted, haystack -> {
            final ContainsHandler<Object, Object> handler = (ContainsHandler<Object, Object>) properties.getHandler(haystack.getClass());
            return handler != null && SimpleExpression.check(needles, needle -> handler.canContain(needle.getClass()) && handler.contains(haystack, needle), false, needlesAnd);
        }, this.isNegated(), haystackAnd);
    }
}
