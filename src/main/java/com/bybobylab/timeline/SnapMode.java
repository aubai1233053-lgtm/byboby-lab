package com.bybobylab.timeline;

/** What edits snap to. Musical modes follow the project tempo and time signature. */
public enum SnapMode {
    OFF("Off"),
    BAR("Bar"),
    BEAT("Beat"),
    HALF_BEAT("1/2 beat"),
    QUARTER_BEAT("1/4 beat"),
    SECOND("Second"),
    TENTH("1/10 second");

    private final String label;

    SnapMode(String label) { this.label = label; }

    public String label() { return label; }

    @Override public String toString() { return label; }
}
