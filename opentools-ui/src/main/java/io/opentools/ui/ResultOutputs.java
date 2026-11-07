package io.opentools.ui;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Flattens a result document into table rows for the Outputs tab.
 */
final class ResultOutputs {
    private ResultOutputs() {
    }

    /**
     * One output row.
     *
     * @param portId output port identifier
     * @param title display title
     * @param path artifact path, empty when the port was not produced
     * @param mediaType MIME type
     * @param primary whether the port is the tool's main output
     * @param index zero-based artifact index, or -1
     * @param count artifact count for the port
     * @param produced whether the port produced an artifact
     * @param exists whether the artifact file currently exists
     */
    record Row(
            String portId,
            String title,
            String path,
            String mediaType,
            boolean primary,
            int index,
            int count,
            boolean produced,
            boolean exists
    ) {
    }

    /**
     * Reads either the keyed {@code outputs} object or the flat
     * {@code artifacts} array.
     *
     * @param root result document
     * @return rows in declaration order
     */
    static List<Row> rows(JsonNode root) {
        List<Row> rows = new ArrayList<>();
        JsonNode outputs = root.path("outputs");
        if (outputs.isObject() && !outputs.isEmpty()) {
            outputs.fields().forEachRemaining(entry -> {
                String portId = entry.getKey();
                JsonNode port = entry.getValue();
                String title = text(port, "title", portId);
                if (port.path("primary").asBoolean(false)) {
                    title = title + " ★";
                }
                String mediaType = text(port, "mediaType", "application/octet-stream");
                JsonNode artifacts = port.path("artifacts");
                int count = artifacts.size();
                if (count == 0) {
                    rows.add(new Row(portId, title, "", mediaType,
                            port.path("primary").asBoolean(false), -1, 0, false, false));
                    return;
                }
                for (int index = 0; index < count; index++) {
                    JsonNode artifact = artifacts.get(index);
                    String path = text(artifact, "path", "");
                    if (path.isBlank()) {
                        continue;
                    }
                    String artifactTitle = text(artifact, "title", title);
                    if (port.path("primary").asBoolean(false) && !artifactTitle.endsWith("★")) {
                        artifactTitle = artifactTitle + " ★";
                    }
                    String rowTitle = count > 1 ? artifactTitle + " [" + (index + 1) + "/" + count + "]" : artifactTitle;
                    rows.add(new Row(portId, rowTitle, path,
                            text(artifact, "mediaType", mediaType),
                            port.path("primary").asBoolean(false), index, count, true, exists(path)));
                }
            });
        } else {
            int index = 0;
            for (JsonNode artifact : root.path("artifacts")) {
                String path = text(artifact, "path", "");
                if (path.isBlank()) {
                    continue;
                }
                String title = text(artifact, "title", fileName(path));
                rows.add(new Row(
                        text(artifact, "port", "out"),
                        title,
                        path,
                        text(artifact, "mediaType", "application/octet-stream"),
                        false,
                        index++,
                        0,
                        true,
                        exists(path)
                ));
            }
        }
        return List.copyOf(rows);
    }

    private static String text(JsonNode node, String field, String fallback) {
        String value = node.path(field).asText("");
        return value.isBlank() ? fallback : value;
    }

    private static String fileName(String path) {
        try {
            Path name = Path.of(path).getFileName();
            return name == null ? path : name.toString();
        } catch (Exception ex) {
            return path;
        }
    }

    private static boolean exists(String path) {
        try {
            return Files.isRegularFile(Path.of(path));
        } catch (Exception ex) {
            return false;
        }
    }
}
