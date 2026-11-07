package io.opentools.api.tool;

/**
 * Describes how many artifacts one named output port may produce.
 */
public enum Cardinality {
    /** Exactly one artifact is required for a successful run. */
    SINGLE,
    /** Zero or one artifact; useful for indexes and conditional reports. */
    OPTIONAL,
    /** Zero or more artifacts; useful for split tools and plot export formats. */
    MULTIPLE
}
