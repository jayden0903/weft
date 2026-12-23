package weft.skript.code.ch.njol.skript.variables;

public abstract class VariablesStorage {

    native boolean accept(String name);

    final native void save(SerializedVariable variable);
}
