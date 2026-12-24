package weft.worldgen.compile;

/** Something in the noise router whose result cannot surely be reproduced: the world is generated Paper's way. */
public final class Unsupported extends RuntimeException {
    public Unsupported(final String what) {
        super(what, null, false, false);
    }
}
