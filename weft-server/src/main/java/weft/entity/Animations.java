package weft.entity;

import weft.Switch;

/**
 * The states of the legs and of the wings, which only a client draws. The server computes them in every turn all the same, and
 * plugins can read them. They approach a value step by step until rounding stops them there. An entity that has stood still for
 * long enough skips the step then, and with it two objects that nothing else in its turn needs.
 */
public final class Animations {

    public static final Switch SWITCH = Switch.of("animations", true);

    private Animations() {
    }
}
