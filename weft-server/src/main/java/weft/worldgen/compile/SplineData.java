package weft.worldgen.compile;

/** One spline: value over one coordinate, given at some places by numbers or by other splines. */
public final class SplineData {
    final int coordinate; // which input of the node
    final float[] locations;
    final float[] derivatives;
    final float[] constants; // where there is no child
    final SplineData[] children;

    public SplineData(final int coordinate, final float[] locations, final float[] derivatives, final float[] constants, final SplineData[] children) {
        for (int i = 1; i < locations.length; ++i) {
            if (!(locations[i - 1] <= locations[i])) {
                throw new Unsupported("a spline with places out of order");
            }
        }
        this.coordinate = coordinate;
        this.locations = locations;
        this.derivatives = derivatives;
        this.constants = constants;
        this.children = children;
    }

    float at(final float[] coordinates) {
        final float f = coordinates[this.coordinate];
        final int last = this.locations.length - 1;
        int i = last;
        while (i >= 0 && f < this.locations[i]) {
            --i;
        }
        if (i < 0 || i == last) {
            final int end = Math.max(i, 0);
            final float value = this.value(end, coordinates);
            final float slope = this.derivatives[end];
            return slope == 0.0F ? value : value + slope * (f - this.locations[end]);
        }
        final float from = this.locations[i];
        final float to = this.locations[i + 1];
        final float t = (f - from) / (to - from);
        final float a = this.value(i, coordinates);
        final float b = this.value(i + 1, coordinates);
        final float c = this.derivatives[i] * (to - from) - (b - a);
        final float d = -this.derivatives[i + 1] * (to - from) + (b - a);
        return a + t * (b - a) + t * (1.0F - t) * (c + t * (d - c));
    }

    private float value(final int i, final float[] coordinates) {
        return this.children[i] == null ? this.constants[i] : this.children[i].at(coordinates);
    }

    double[] limits(final Node[] coordinates) {
        final Node input = coordinates[this.coordinate];
        if (!(input.lo > -1.0E30 && input.hi < 1.0E30)) {
            return new double[]{Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY};
        }
        final int count = this.locations.length;
        final double[][] values = new double[count][];
        for (int i = 0; i < count; ++i) {
            values[i] = this.children[i] == null ? new double[]{this.constants[i], this.constants[i]} : this.children[i].limits(coordinates);
        }
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < count; ++i) {
            double reach = 0.0;
            if (i == 0) {
                reach = Math.max(reach, Math.abs(this.derivatives[0]) * Math.max(0.0, this.locations[0] - input.lo));
            }
            if (i == count - 1) {
                reach = Math.max(reach, Math.abs(this.derivatives[i]) * Math.max(0.0, input.hi - this.locations[i]));
            }
            lo = Math.min(lo, values[i][0] - reach);
            hi = Math.max(hi, values[i][1] + reach);
            if (i + 1 < count) {
                final double width = (double) this.locations[i + 1] - this.locations[i];
                final double low = Math.min(values[i][0], values[i + 1][0]);
                final double high = Math.max(values[i][1], values[i + 1][1]);
                final double bend = 0.25 * (Math.max(Math.abs(this.derivatives[i]), Math.abs(this.derivatives[i + 1])) * width + high - low);
                lo = Math.min(lo, low - bend);
                hi = Math.max(hi, high + bend);
            }
        }
        // these are floats
        final double slack = Math.max(Math.abs(lo), Math.abs(hi)) * 1.0E-5;
        return Limits.wide(lo - slack, hi + slack);
    }
}
