package io.opentools.api.tool;

/**
 * Describes how many artifacts one named output port may produce.
 */
public enum Cardinality {
    /** Exactly one artifact is required for a successful run. */
    SINGLE,
    /** Zero or one artifact; useful for optional reports and single-file exports. */
    OPTIONAL_SINGLE,
    /** One or more artifacts; useful for split tools that always emit at least one part. */
    MULTIPLE,
    /** Zero or more artifacts; useful for optional multi-file outputs. */
    OPTIONAL_MULTIPLE;

    /**
     * Returns whether this cardinality permits more than one artifact.
     *
     * @return {@code true} for {@link #MULTIPLE} and {@link #OPTIONAL_MULTIPLE}
     */
    public boolean allowsMultiple() {
        return this == MULTIPLE || this == OPTIONAL_MULTIPLE;
    }

    /**
     * Returns whether at least one artifact is required.
     *
     * @return {@code true} for {@link #SINGLE} and {@link #MULTIPLE}
     */
    public boolean requiresArtifact() {
        return this == SINGLE || this == MULTIPLE;
    }
}
