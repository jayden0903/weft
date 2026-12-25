package weft.ai;

import java.util.AbstractList;
import java.util.List;
import java.util.Optional;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.WeightedRandom;
import net.minecraft.world.entity.ai.behavior.LongJumpToRandomPos;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The places that a goat or a frog may jump to, of which it draws one after the other by weight until it finds a good one. Paper adds up the weights of all that are left for every draw, looks for
 * the drawn one from the front and takes it out of the middle of the list: with the 1,330 places around a goat among which none is good that is one tick of 10 to 30 ms.
 *
 * <p>Here the sums of the weights lie in a tree, so a draw takes some ten steps. The order of the places, the random numbers and what is drawn are the same.</p>
 */
public final class JumpSites extends AbstractList<LongJumpToRandomPos.PossibleJump> {

    private static final Switch SWITCH = Switch.of("jumpsites", true);

    private final LongJumpToRandomPos.PossibleJump[] sites; // null where one was taken
    private final int[] sums; // a Fenwick tree, from 1 on
    private final int top;
    private int total;
    private int size;

    private JumpSites(final List<LongJumpToRandomPos.PossibleJump> sites, final int total) {
        this.sites = sites.toArray(new LongJumpToRandomPos.PossibleJump[0]);
        this.size = this.sites.length;
        this.total = total;
        this.sums = new int[this.size + 1];
        this.top = Integer.highestOneBit(this.size);
        for (int i = 1; i <= this.size; ++i) {
            this.sums[i] += this.sites[i - 1].getWeight().asInt();
            final int above = i + (i & -i);
            if (above <= this.size) {
                this.sums[above] += this.sums[i];
            }
        }
    }

    public static List<LongJumpToRandomPos.PossibleJump> of(final List<LongJumpToRandomPos.PossibleJump> sites) {
        return !SWITCH.on() || sites.isEmpty() ? sites : new JumpSites(sites, WeightedRandom.getTotalWeight(sites));
    }

    /** {@code WeightedRandom.getRandomItem}, and what it returns is taken out of the list. */
    public Optional<LongJumpToRandomPos.PossibleJump> take(final RandomSource random) {
        if (this.total == 0) {
            return Optional.empty();
        }
        final int drawn = random.nextInt(this.total);
        // the first place with a sum of weights up to and with it above the drawn number
        int index = 0;
        int left = drawn;
        for (int step = this.top; step != 0; step >>= 1) {
            final int next = index + step;
            if (next < this.sums.length && this.sums[next] <= left) {
                index = next;
                left -= this.sums[next];
            }
        }
        final LongJumpToRandomPos.PossibleJump site = this.sites[index];
        if (Weft.VERIFY) {
            Verify.check("jumpsites", WeightedRandom.getTotalWeight(this) == this.total && WeightedRandom.getWeightedItem(this, drawn).orElse(null) == site, () -> drawn + " of " + this.total);
        }
        final int weight = site.getWeight().asInt();
        this.sites[index] = null;
        this.total -= weight;
        --this.size;
        for (int i = index + 1; i < this.sums.length; i += i & -i) {
            this.sums[i] -= weight;
        }
        return Optional.of(site);
    }

    @Override
    public LongJumpToRandomPos.PossibleJump get(final int index) {
        int at = index;
        for (final LongJumpToRandomPos.PossibleJump site : this.sites) {
            if (site != null && at-- == 0) {
                return site;
            }
        }
        throw new IndexOutOfBoundsException(index);
    }

    @Override
    public int size() {
        return this.size;
    }
}
