package weft.skript.code.org.skriptlang.skript.lang.arithmetic;

public interface Operation<L, R, T> {

    T calculate(L left, R right);
}
