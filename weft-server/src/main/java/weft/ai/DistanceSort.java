package weft.ai;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import weft.Verify;
import weft.Weft;

/**
 * {@code list.sort(Comparator.comparingDouble(from::distanceToSqr))}, which computes two distances per comparison, with
 * one distance per entity. Both sorts are stable, so they give the same order.
 */
public final class DistanceSort {

    /** Longest run that insertion sort makes before runs are merged. */
    private static final int RUN = 16;

    private DistanceSort() {
    }

    public static void sort(final List<LivingEntity> list, final LivingEntity from) {
        final List<LivingEntity> expected;
        if (Weft.VERIFY) {
            expected = new ArrayList<>(list);
            expected.sort(Comparator.comparingDouble(from::distanceToSqr));
        } else {
            expected = null;
        }
        final int size = list.size();
        if (size > 1) {
            final LivingEntity[] entities = list.toArray(new LivingEntity[size]);
            final double[] distances = new double[size];
            for (int i = 0; i < size; ++i) {
                distances[i] = from.distanceToSqr(entities[i]);
            }
            final LivingEntity[] sorted = sort(entities, distances);
            for (int i = 0; i < size; ++i) {
                list.set(i, sorted[i]);
            }
        }
        if (expected != null) {
            boolean same = expected.size() == list.size();
            for (int i = 0; same && i < size; ++i) {
                same = expected.get(i) == list.get(i);
            }
            Verify.check("sensor.sort", same, () -> size + " entities around " + from);
        }
    }

    private static <T extends Entity> T[] sort(final T[] entities, final double[] distances) {
        final int size = entities.length;
        for (int start = 0; start < size; start += RUN) {
            final int end = Math.min(start + RUN, size);
            for (int i = start + 1; i < end; ++i) {
                final T entity = entities[i];
                final double distance = distances[i];
                int to = i;
                while (to > start && Double.compare(distances[to - 1], distance) > 0) {
                    entities[to] = entities[to - 1];
                    distances[to] = distances[to - 1];
                    --to;
                }
                entities[to] = entity;
                distances[to] = distance;
            }
        }
        if (size <= RUN) {
            return entities;
        }
        T[] source = entities;
        double[] sourceDistances = distances;
        T[] target = entities.clone();
        double[] targetDistances = new double[size];
        for (int width = RUN; width < size; width *= 2) {
            for (int start = 0; start < size; start += 2 * width) {
                final int middle = Math.min(start + width, size);
                final int end = Math.min(start + 2 * width, size);
                int left = start;
                int right = middle;
                for (int to = start; to < end; ++to) {
                    // equal distances: the left one first, it was first in the list
                    final int next = right >= end || left < middle && Double.compare(sourceDistances[left], sourceDistances[right]) <= 0 ? left++ : right++;
                    target[to] = source[next];
                    targetDistances[to] = sourceDistances[next];
                }
            }
            final T[] swap = source;
            source = target;
            target = swap;
            final double[] swapDistances = sourceDistances;
            sourceDistances = targetDistances;
            targetDistances = swapDistances;
        }
        return source;
    }
}
