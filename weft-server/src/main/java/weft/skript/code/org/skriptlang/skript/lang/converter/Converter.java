package weft.skript.code.org.skriptlang.skript.lang.converter;

public interface Converter<F, T> {

    T convert(F from);
}
