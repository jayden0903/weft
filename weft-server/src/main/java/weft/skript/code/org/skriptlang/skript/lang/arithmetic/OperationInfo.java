package weft.skript.code.org.skriptlang.skript.lang.arithmetic;

public record OperationInfo<L, R, T>(Class<L> left, Class<R> right, Class<T> returnType, Operation<L, R, T> operation) {
}
