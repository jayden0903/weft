package weft.worldgen.compile;

/** The random table of one Perlin noise, in pairs: the noise always asks for two neighbours. Read-only. */
public final class Octave {
    final short[] pairs = new short[256]; // p[i] | p[i + 1] << 8
    final byte[] gradients = new byte[256]; // p[i] & 15 | (p[i + 1] & 15) << 4
    final double x;
    final double y;
    final double z;

    public Octave(final byte[] p, final double x, final double y, final double z) {
        for (int i = 0; i < 256; ++i) {
            final int a = p[i] & 255;
            final int b = p[i + 1 & 255] & 255;
            this.pairs[i] = (short) (a | b << 8);
            this.gradients[i] = (byte) (a & 15 | (b & 15) << 4);
        }
        this.x = x;
        this.y = y;
        this.z = z;
    }
}
