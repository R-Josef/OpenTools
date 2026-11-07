package io.opentools.api.tool;

import java.nio.file.Path;
import java.util.Objects;

/**
 * A file produced by a tool.
 *
 * @param path artifact path
 * @param title display title
 * @param mediaType MIME type, using {@code application/octet-stream} when omitted
 * @param port output port identifier, defaulting to {@value #DEFAULT_PORT}
 */
public record OutputArtifact(Path path, String title, String mediaType, String port) {
    /** Port used by tools that produce one unnamed output. */
    public static final String DEFAULT_PORT = "out";

    /**
     * Creates an artifact on the default {@code out} port.
     *
     * @param path artifact path
     * @param title display title
     * @param mediaType MIME type
     */
    public OutputArtifact(Path path, String title, String mediaType) {
        this(path, title, mediaType, DEFAULT_PORT);
    }

    /**
     * Creates an artifact.
     *
     * @param path artifact path
     * @param title display title
     * @param mediaType MIME type, using {@code application/octet-stream} when omitted
     * @param port output port identifier
     */
    public OutputArtifact {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(title, "title");
        mediaType = mediaType == null ? "application/octet-stream" : mediaType;
        port = port == null || port.isBlank() ? DEFAULT_PORT : port.trim();
    }
}
