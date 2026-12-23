package weft.skript.code.ch.njol.skript.classes;

public class ClassInfo<T> {

    public native Class<T> getC();

    public native Class<?> getSerializeAs();

    public native Serializer<? super T> getSerializer();

    public native Parser<? super T> getParser();
}
