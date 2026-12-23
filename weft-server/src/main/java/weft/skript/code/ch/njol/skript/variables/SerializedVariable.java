package weft.skript.code.ch.njol.skript.variables;

import weft.compat.ClassTemplate.Add;

public class SerializedVariable {

    public static final class Value {
    }

    public String name;
    public Value value;

    /** Set in place of the value while nobody has turned it into bytes yet. Never changes its content. */
    @Add
    Object weft$raw;

    public SerializedVariable(final String name, final Value value) {
    }
}
