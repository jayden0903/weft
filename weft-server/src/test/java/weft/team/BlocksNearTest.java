package weft.team;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity;
import net.minecraft.world.level.block.entity.vault.VaultBlockEntity;
import net.minecraft.world.level.block.entity.vault.VaultConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlocksNearTest {

    private record Block(BlockPos pos, double reach) {

        boolean meets(final double[] box) {
            return box[0] <= this.pos.getX() + 1 + this.reach && box[1] >= this.pos.getX() - this.reach && box[2] <= this.pos.getZ() + 1 + this.reach && box[3] >= this.pos.getZ() - this.reach
                && box[4] <= this.pos.getY() + 1 + this.reach && box[5] >= this.pos.getY() - this.reach;
        }
    }

    private static double[] box(final double x, final double y, final double z, final double wide, final double high) {
        return new double[] {x - wide, x + wide, z - wide, z + wide, y - high, y + high};
    }

    @Test
    void itFindsTheSameAsLookingAtAll() {
        final SplittableRandom random = new SplittableRandom(15L);
        final double[] reaches = {3.0, 4.0, 8.0, 14.0, 18.0, 40.0, 130.0};
        int met = 0;
        for (int round = 0; round < 200; ++round) {
            final int wide = 1 << random.nextInt(3, 10);
            final int middle = random.nextInt(-3, 4) * 1_000_003; // also where numbers are below zero, and at the edge of the world
            final List<Block> blocks = new ArrayList<>();
            final BlocksNear near = new BlocksNear();
            for (int i = 0, count = random.nextInt(60); i < count; ++i) {
                final Block block = new Block(new BlockPos(middle + random.nextInt(-wide, wide), random.nextInt(-64, 320), middle + random.nextInt(-wide, wide)),
                    reaches[random.nextInt(random.nextInt(1, reaches.length + 1))]);
                blocks.add(block);
                near.add(block.pos(), block.reach());
            }
            assertEquals(blocks.size(), near.size());
            for (int i = 0; i < 400; ++i) {
                final double[] box = box(middle + random.nextDouble(-wide - 50.0, wide + 50.0), random.nextDouble(-80.0, 340.0), middle + random.nextDouble(-wide - 50.0, wide + 50.0),
                    random.nextDouble(0.3, 3.9), random.nextDouble(0.9, 3.9));
                final boolean meets = blocks.stream().anyMatch(block -> block.meets(box));
                assertEquals(meets, near.meets(box, 0));
                met += meets ? 1 : 0;
            }
        }
        assertTrue(met > 1_000 && met < 79_000, "met " + met);
    }

    @Test
    void whoeverIsVeryFastWaits() {
        final BlocksNear near = new BlocksNear();
        assertTrue(near.meets(box(0.0, 0.0, 0.0, 4.5, 1.0), 0));
        assertTrue(near.meets(box(0.0, 0.0, 0.0, 1.0, 4.5), 0));
        assertTrue(near.meets(box(Double.NaN, 0.0, 0.0, 1.0, 1.0), 0));
        assertEquals(false, near.meets(box(0.0, 0.0, 0.0, 1.0, 1.0), 0));
    }

    @Test
    void nobodyKnowsHowFarOtherBlockEntitiesReach() {
        assertEquals(-1.0, BlocksNear.reach(null));
        assertEquals(true, new BlocksNear().areAllNear(80L));
    }

    private record Ticker(BlockEntity weft$blockEntity) implements TickingBlockEntity {

        @Override
        public void tick() {
        }

        @Override
        public boolean isRemoved() {
            return this.weft$blockEntity.isRemoved();
        }

        @Override
        public BlockPos getPos() {
            return this.weft$blockEntity.getBlockPos();
        }

        @Override
        public String getType() {
            return "spawner";
        }

        @Override
        public boolean weft$mayRunPluginCode() {
            return false;
        }
    }

    /** What {@code ((CreatureSpawner)block.getState(false)).setRequiredPlayerRange(60)} does: it writes one number, and nobody hears of it. */
    @Test
    void aSpawnerThatGetsAnotherRange() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final BlocksNear near = new BlocksNear();
        final SpawnerBlockEntity first = new SpawnerBlockEntity(new BlockPos(500, 64, 0), Blocks.SPAWNER.defaultBlockState());
        final SpawnerBlockEntity spawner = new SpawnerBlockEntity(new BlockPos(0, 64, 0), Blocks.SPAWNER.defaultBlockState());
        near.make(List.of(new Ticker(first), new Ticker(spawner)));
        final double[] player = box(40.0, 65.0, 0.0, 0.3, 0.9);
        near.lookAgain();
        assertEquals(false, near.meets(player, 0));

        spawner.getSpawner().requiredPlayerRange = 60;
        near.lookAgain();
        assertEquals(true, near.meets(player, 0));
        assertEquals(3, near.size());
        near.lookAgain();
        assertEquals(3, near.size());

        assertEquals(2, near.elastics());
        first.setRemoved();
        spawner.getSpawner().spawnRange = 80;
        near.lookAgain();
        assertEquals(1, near.elastics());
        assertEquals(true, near.meets(box(75.0, 65.0, 0.0, 0.3, 0.9), 0));
        assertEquals(true, near.areAllNear(1L));
        spawner.getSpawner().spawnRange = 1_000;
        near.lookAgain();
        assertEquals(false, near.areAllNear(1L));
    }

    /** The same for the other two that have such numbers: they get a new object with the numbers in it, or a new number. */
    @Test
    void aTrialSpawnerAndAVaultThatGetAnotherRange() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final BlocksNear near = new BlocksNear();
        final TrialSpawnerBlockEntity trial = new TrialSpawnerBlockEntity(new BlockPos(0, 64, 0), Blocks.TRIAL_SPAWNER.defaultBlockState());
        final VaultBlockEntity vault = new VaultBlockEntity(new BlockPos(0, 64, 500), Blocks.VAULT.defaultBlockState());
        near.make(List.of(new Ticker(trial), new Ticker(vault)));
        near.lookAgain();
        assertEquals(2, near.size());

        final double[] atTheTrial = box(40.0, 65.0, 0.0, 0.3, 0.9);
        assertEquals(false, near.meets(atTheTrial, 0));
        trial.getTrialSpawner().requiredPlayerRange = 60;
        near.lookAgain();
        assertEquals(true, near.meets(atTheTrial, 0));

        final double[] atTheVault = box(40.0, 65.0, 500.0, 0.3, 0.9);
        assertEquals(false, near.meets(atTheVault, 0));
        final VaultConfig config = vault.getConfig();
        vault.setConfig(new VaultConfig(config.lootTable(), 4.0, 60.0, config.keyItem(), config.overrideLootTableToDisplay()));
        near.lookAgain();
        assertEquals(true, near.meets(atTheVault, 0));
        assertEquals(4, near.size());
        near.lookAgain();
        assertEquals(4, near.size());
        assertEquals(true, near.areAllNear(1L));
    }
}
