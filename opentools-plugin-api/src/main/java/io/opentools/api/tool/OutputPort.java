package io.opentools.api.tool;

import java.util.Objects;

/**
 * Declares one named output a tool can produce.
 *
 * @param id stable port identifier within the tool
 * @param title display title
 * @param mediaType MIME type of the produced files
 * @param cardinality how many artifacts the port may carry
 * @param primary whether this is the tool's main output
 */
public record OutputPort(
        String id,
        String title,
        String mediaType,
        Cardinality cardinality,
        boolean primary
) {
    /**
     * Creates an output port.
     *
     * @param id stable port identifier within the tool
     * @param title display title
     * @param mediaType MIME type of the produced files
     * @param cardinality how many artifacts the port may carry
     * @param primary whether this is the tool's main output
     */
    public OutputPort {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(title, "title");
        mediaType = mediaType == null ? "application/octet-stream" : mediaType;
        cardinality = cardinality == null ? Cardinality.SINGLE : cardinality;
    }

    /**
     * Declares a port that must produce exactly one artifact.
     *
     * @param id stable port identifier
     * @param title display title
     * @param mediaType MIME type
     * @return output port
     */
    public static OutputPort single(String id, String title, String mediaType) {
        return new OutputPort(id, title, mediaType, Cardinality.SINGLE, false);
    }

    /**
     * Declares a port that must produce exactly one artifact and is the main result.
     *
     * @param id stable port identifier
     * @param title display title
     * @param mediaType MIME type
     * @return output port
     */
    public static OutputPort primary(String id, String title, String mediaType) {
        return new OutputPort(id, title, mediaType, Cardinality.SINGLE, true);
    }

    /**
     * Declares a port that may produce zero or one artifact.
     *
     * @param id stable port identifier
     * @param title display title
     * @param mediaType MIME type
     * @return output port
     */
    public static OutputPort optional(String id, String title, String mediaType) {
        return new OutputPort(id, title, mediaType, Cardinality.OPTIONAL_SINGLE, false);
    }

    /**
     * Declares a port that must produce one or more artifacts.
     *
     * @param id stable port identifier
     * @param title display title
     * @param mediaType MIME type
     * @return output port
     */
    public static OutputPort multiple(String id, String title, String mediaType) {
        return new OutputPort(id, title, mediaType, Cardinality.MULTIPLE, false);
    }

    /**
     * Declares a port that may produce zero or more artifacts.
     *
     * @param id stable port identifier
     * @param title display title
     * @param mediaType MIME type
     * @return output port
     */
    public static OutputPort optionalMultiple(String id, String title, String mediaType) {
        return new OutputPort(id, title, mediaType, Cardinality.OPTIONAL_MULTIPLE, false);
    }
}
