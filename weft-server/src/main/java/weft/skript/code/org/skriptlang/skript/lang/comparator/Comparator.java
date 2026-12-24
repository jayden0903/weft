package weft.skript.code.org.skriptlang.skript.lang.comparator;

public interface Comparator<T1, T2> {

    Relation compare(T1 first, T2 second);
}
