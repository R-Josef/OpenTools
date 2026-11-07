package io.opentools.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ResultOutputsTest {
    @TempDir
    Path tempDir;

    @Test
    void flattensKeyedOutputPortsInDeclarationOrder() throws Exception {
        Path existing = tempDir.resolve("best-hits.tsv");
        Files.writeString(existing, "hit\n");
        Path first = tempDir.resolve("part-1.txt");
        Path second = tempDir.resolve("part-2.txt");
        Files.writeString(first, "one");
        Files.writeString(second, "two");

        Map<String, Object> outputs = new LinkedHashMap<>();
        outputs.put("bestHits", port("Best hits", "SINGLE", true,
                artifact("bestHits", "Best hits", existing)));
        outputs.put("parts", port("Parts", "MULTIPLE", false,
                artifact("parts", "Part 1", first),
                artifact("parts", "Part 2", second)));
        outputs.put("index", port("Index", "OPTIONAL_SINGLE", false));
        JsonNode root = new ObjectMapper().valueToTree(Map.of("outputs", outputs));

        List<ResultOutputs.Row> rows = ResultOutputs.rows(root);

        assertEquals(4, rows.size());
        assertTrue(rows.get(0).title().contains("★"));
        assertEquals(existing.toString(), rows.get(0).path());
        assertTrue(rows.get(0).exists());
        assertEquals("Part 1 [1/2]", rows.get(1).title());
        assertEquals(first.toString(), rows.get(1).path());
        assertEquals("Part 2 [2/2]", rows.get(2).title());
        assertFalse(rows.get(3).produced());
        assertEquals("", rows.get(3).path());
    }

    @Test
    void fallsBackToFlatArtifactsAndReportsMissingFiles() throws Exception {
        Path existing = tempDir.resolve("result.tsv");
        Files.writeString(existing, "value\n");
        Path missing = tempDir.resolve("missing.tsv");
        Map<String, Object> root = Map.of("artifacts", List.of(
                artifact("out", "Result", existing),
                artifact("report", "Report", missing)
        ));

        List<ResultOutputs.Row> rows = ResultOutputs.rows(new ObjectMapper().valueToTree(root));

        assertEquals(2, rows.size());
        assertEquals("Result", rows.get(0).title());
        assertTrue(rows.get(0).exists());
        assertEquals("Report", rows.get(1).title());
        assertTrue(rows.get(1).produced());
        assertFalse(rows.get(1).exists());
    }

    private static Map<String, Object> port(
            String title,
            String cardinality,
            boolean primary,
            Map<String, Object>... artifacts
    ) {
        Map<String, Object> port = new LinkedHashMap<>();
        port.put("title", title);
        port.put("mediaType", "text/tab-separated-values");
        port.put("cardinality", cardinality);
        port.put("primary", primary);
        port.put("artifacts", List.of(artifacts));
        return port;
    }

    private static Map<String, Object> artifact(String port, String title, Path path) {
        Map<String, Object> artifact = new LinkedHashMap<>();
        artifact.put("port", port);
        artifact.put("title", title);
        artifact.put("path", path.toString());
        artifact.put("mediaType", "text/tab-separated-values");
        return artifact;
    }
}
