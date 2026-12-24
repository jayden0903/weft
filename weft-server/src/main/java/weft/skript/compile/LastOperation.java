package weft.skript.compile;

/** What a calculation in a script found for two classes, null for nothing. The classes are those of numbers and the like. */
public record LastOperation(Class<?> left, Class<?> right, Object found) {
}
