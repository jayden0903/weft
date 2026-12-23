package weft.skript.code.ch.njol.skript.structures;

import weft.skript.code.org.skriptlang.skript.lang.script.ScriptData;

public class StructVariables {

    public static class DefaultVariables implements ScriptData {

        public native void add(String variable, Class<?>... hints);
    }
}
