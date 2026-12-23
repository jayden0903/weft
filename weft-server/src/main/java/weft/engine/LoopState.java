package weft.engine;

/** What a thread is doing for an {@link AheadLoop}. */
public final class LoopState {

    volatile boolean reading;
    long paused; // during this item
    long busy; // written while it reads, and taken by the main thread while it does not
}
