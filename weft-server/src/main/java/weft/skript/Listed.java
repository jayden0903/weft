package weft.skript;

import java.util.List;

/**
 * A list that holds until something is added or removed.
 *
 * @param changes how often that had happened before the list was made
 */
public record Listed(List<?> list, int changes) {
}
