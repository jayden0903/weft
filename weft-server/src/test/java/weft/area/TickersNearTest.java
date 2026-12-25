package weft.area;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TickersNearTest {

    private record Ticker(BlockEntity weft$blockEntity) implements TickingBlockEntity {

        @Override
        public void tick() {
        }

        @Override
        public boolean isRemoved() {
            return false;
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

    /** A plugin has written another range into it since the last tick, without a word to the level. */
    @Test
    void theRangeOfASpawnerIsThatOfThisTick() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final Tickers tickers = new Tickers(Mockito.mock(ServerLevel.class));
        final SpawnerBlockEntity spawner = new SpawnerBlockEntity(new BlockPos(0, 64, 0), Blocks.SPAWNER.defaultBlockState());
        tickers.add(new Ticker(spawner));
        assertTrue(tickers.near(true).areAllNear(1L));
        spawner.getSpawner().requiredPlayerRange = 1_000;
        assertTrue(tickers.near(false).areAllNear(1L));
        assertFalse(tickers.near(true).areAllNear(1L));
    }
}
