package weft.area;

import java.util.List;
import javax.annotation.Nullable;

/** What was one for the whole level and is one for each area now. */
public interface Divided<T> {

    /** That of the area which has this chunk, or null if none has it. */
    @Nullable
    T at(int chunkX, int chunkZ);

    List<T> all();
}
