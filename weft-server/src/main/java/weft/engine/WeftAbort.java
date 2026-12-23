package weft.engine;

/** "No answer inside a parallel loop." Thrown by the guards in the server code, see {@link WeftEngine#inLoop()}. */
public final class WeftAbort extends RuntimeException {

    public static final WeftAbort INSTANCE = new WeftAbort();

    private WeftAbort() {
        super("not available inside a parallel loop", null, false, false);
    }
}
