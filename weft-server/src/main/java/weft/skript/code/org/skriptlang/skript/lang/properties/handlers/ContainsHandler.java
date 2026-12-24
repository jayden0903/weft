package weft.skript.code.org.skriptlang.skript.lang.properties.handlers;

import weft.skript.code.org.skriptlang.skript.lang.properties.handlers.base.PropertyHandler;

public interface ContainsHandler<C, E> extends PropertyHandler<C> {

    boolean contains(C container, E element);

    boolean canContain(Class<?> type);
}
