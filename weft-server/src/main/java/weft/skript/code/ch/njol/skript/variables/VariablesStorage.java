package weft.skript.code.ch.njol.skript.variables;

public abstract class VariablesStorage {

    protected final Object connectionLock = null;

    native boolean accept(String name);

    final native void save(SerializedVariable variable);
}
