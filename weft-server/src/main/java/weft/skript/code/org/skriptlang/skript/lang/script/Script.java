package weft.skript.code.org.skriptlang.skript.lang.script;

import weft.skript.code.ch.njol.skript.config.Config;

public final class Script {

    public native Config getConfig();

    public native <T extends ScriptData> T getData(Class<T> type);
}
