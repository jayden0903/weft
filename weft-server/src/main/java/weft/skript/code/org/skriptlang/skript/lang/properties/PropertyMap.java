package weft.skript.code.org.skriptlang.skript.lang.properties;

import weft.skript.code.org.skriptlang.skript.lang.properties.handlers.base.PropertyHandler;

public class PropertyMap<H extends PropertyHandler<?>> {

    public native H getHandler(Class<?> type);
}
