package weft.skript;

import java.util.List;
import weft.skript.compile.Together;

/**
 * A list that holds until something is added or removed.
 *
 * @param changes how often that had happened before the list was made
 * @param still   knows which of them would do nothing, null if none of them is ever asked
 */
public record Listed(List<?> list, int changes, Together still) {
}
