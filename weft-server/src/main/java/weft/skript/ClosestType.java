package weft.skript;

/**
 * The entity type that is closest to a class.
 *
 * @param type of the closest entry, null if no entry fits
 * @param entries how many there were. The list only grows, so another number means this has to be asked again
 */
public record ClosestType(Class<?> type, int entries) {
}
