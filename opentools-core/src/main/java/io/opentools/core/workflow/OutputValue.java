package io.opentools.core.workflow;

import io.opentools.api.tool.Cardinality;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The artifacts produced by one named output port.
 *
 * @param port output port identifier
 * @param title display title
 * @param mediaType MIME type
 * @param cardinality declared cardinality
 * @param primary whether this is the tool's main output
 * @param artifacts produced artifacts
 */
public record OutputValue(
        String port,
        String title,
        String mediaType,
        Cardinality cardinality,
        boolean primary,
        List<OutputArtifactRef> artifacts
) {
    /**
     * Creates an output value.
     *
     * @param port output port identifier
     * @param title display title
     * @param mediaType MIME type
     * @param cardinality declared cardinality
     * @param primary whether this is the tool's main output
     * @param artifacts produced artifacts
     */
    public OutputValue {
        artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
        cardinality = cardinality == null ? Cardinality.OPTIONAL_MULTIPLE : cardinality;
    }

    /**
     * Returns artifact paths in declaration order.
     *
     * @return artifact paths
     */
    public List<String> paths() {
        return artifacts.stream().map(OutputArtifactRef::path).toList();
    }

    /**
     * Converts this value to the JSON-compatible shape used in workflow results.
     *
     * @return map representation
     */
    public Map<String, Object> toMap() {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("title", title);
        document.put("mediaType", mediaType);
        document.put("cardinality", cardinality.name());
        document.put("primary", primary);
        document.put("artifacts", artifacts.stream().map(artifact -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("port", artifact.port());
            item.put("title", artifact.title());
            item.put("path", artifact.path());
            item.put("mediaType", artifact.mediaType());
            return item;
        }).toList());
        return document;
    }
}
