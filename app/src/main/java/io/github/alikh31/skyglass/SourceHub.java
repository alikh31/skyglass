package io.github.alikh31.skyglass;

/** The source currently shown on the glasses. */
final class SourceHub {
    static final SourceHub I = new SourceHub();
    private volatile Source current;

    Source current() { return current; }

    synchronized void set(Source s) {
        Source old = current;
        if (old == s) return;
        current = s;
        if (old != null) old.stop();
        if (s != null) s.start();
    }
}
