package weft.skript.code.org.skriptlang.skript.lang.comparator;

public enum Relation {
    EQUAL,
    NOT_EQUAL,
    GREATER,
    GREATER_OR_EQUAL,
    SMALLER,
    SMALLER_OR_EQUAL;

    public native boolean isImpliedBy(Relation other);
}
