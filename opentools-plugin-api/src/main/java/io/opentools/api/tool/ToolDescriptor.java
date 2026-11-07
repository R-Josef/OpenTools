package io.opentools.api.tool;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Metadata describing one tool for discovery, forms, and documentation.
 *
 * @param id stable tool identifier
 * @param name fallback display name, usually in English
 * @param description fallback tool summary, usually in English
 * @param category tool category
 * @param aliases alternate search names
 * @param inputFormats accepted input labels
 * @param outputFormats produced output labels
 * @param version tool implementation version
 * @param parameters input parameter definitions
 * @param outputs named output ports
 */
public record ToolDescriptor(
        String id,
        String name,
        String description,
        String category,
        List<String> aliases,
        List<String> inputFormats,
        List<String> outputFormats,
        String version,
        List<ToolParameter> parameters,
        List<OutputPort> outputs
) {
    /**
     * Creates a descriptor with a fallback {@code out} port for tools that do not
     * declare outputs. The fallback accepts zero or one artifact; plugins that
     * can produce multiple files should declare their named output ports.
     *
     * @param id stable tool identifier
     * @param name fallback display name
     * @param description fallback tool summary
     * @param category tool category
     * @param aliases alternate search names
     * @param inputFormats accepted input labels
     * @param outputFormats produced output labels
     * @param version tool implementation version
     * @param parameters input parameter definitions
     */
    public ToolDescriptor(
            String id,
            String name,
            String description,
            String category,
            List<String> aliases,
            List<String> inputFormats,
            List<String> outputFormats,
            String version,
            List<ToolParameter> parameters
    ) {
        this(id, name, description, category, aliases, inputFormats, outputFormats,
                version, parameters, null);
    }

    /**
     * Creates a tool descriptor.
     *
     * @param id stable tool identifier
     * @param name fallback display name
     * @param description fallback tool summary
     * @param category tool category
     * @param aliases alternate search names
     * @param inputFormats accepted input labels
     * @param outputFormats produced output labels
     * @param version tool implementation version
     * @param parameters input parameter definitions
     * @param outputs named output ports
     */
    public ToolDescriptor {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(category, "category");
        aliases = aliases == null ? List.of() : List.copyOf(aliases);
        inputFormats = inputFormats == null ? List.of() : List.copyOf(inputFormats);
        outputFormats = outputFormats == null ? List.of() : List.copyOf(outputFormats);
        version = version == null ? "1.0.0" : version;
        parameters = parameters == null ? List.of() : List.copyOf(parameters);
        outputs = outputs == null
                ? List.of(new OutputPort(
                        OutputArtifact.DEFAULT_PORT,
                        "Output",
                        "application/octet-stream",
                        Cardinality.OPTIONAL_SINGLE,
                        true
                ))
                : List.copyOf(outputs);
        Set<String> ids = new HashSet<>();
        for (OutputPort output : outputs) {
            if (!ids.add(output.id())) {
                throw new IllegalArgumentException("Duplicate output port: " + output.id());
            }
        }
    }

    /**
     * Returns searchable text assembled from descriptor metadata.
     *
     * @return lowercase search text
     */
    public String searchText() {
        return String.join(" ", id, name, description, category,
                String.join(" ", aliases),
                String.join(" ", inputFormats),
                String.join(" ", outputFormats),
                String.join(" ", outputs.stream().map(OutputPort::title).toList())).toLowerCase();
    }
}
