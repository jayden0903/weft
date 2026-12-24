package weft.worldgen.compile;

import net.minecraft.world.level.levelgen.NoiseSettings;

/** The cells of a chunk. */
record Grid(int minY, int height, int cellWidth, int cellHeight, int cells, int cellsY) {
    static Grid of(final NoiseSettings settings) {
        final int width = settings.getCellWidth();
        final int height = settings.getCellHeight();
        if (16 % width != 0 || 16 % height != 0 || settings.height() % 16 != 0 || Math.floorMod(settings.minY(), 16) != 0 || settings.height() <= 0) {
            throw new Unsupported("cells that do not fill the chunk");
        }
        return new Grid(settings.minY(), settings.height(), width, height, 16 / width, settings.height() / height);
    }

    int columns() {
        return (this.cells + 1) * (this.cells + 1);
    }

    /** Corners in a column. */
    int cornersY() {
        return this.cellsY + 1;
    }

    /** Heights are worked on in pieces of up to 64. */
    int parts() {
        return (this.cornersY() + 63) / 64;
    }

    int blocks() {
        return this.cellWidth * this.cellWidth * this.cellHeight;
    }

    int cornerHeight(final int i) {
        return this.minY + i * this.cellHeight;
    }
}
