package io.opentools.core.workflow;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentools.core.workspace.Project;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Persists workflow run snapshots under {@code workflow-runs/<runId>/}.
 */
public final class WorkflowRunStore {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<Map<String, Object>>> STEPS =
            new TypeReference<>() {
            };

    private final Path root;

    /**
     * Creates a store rooted in a project.
     *
     * @param project project whose root contains {@code workflow-runs}
     */
    public WorkflowRunStore(Project project) {
        this(project.root().resolve("workflow-runs"));
    }

    /**
     * Creates a store at an explicit root.
     *
     * @param root run-record directory
     */
    public WorkflowRunStore(Path root) {
        this.root = root;
    }

    /**
     * Returns the run-record root.
     *
     * @return run-record directory
     */
    public Path root() {
        return root;
    }

    /**
     * Saves one workflow run and returns its identifier.
     *
     * @param spec workflow definition
     * @param result runner result map
     * @param startedAt run start time
     * @return generated run identifier
     * @throws IOException when the record cannot be written
     */
    public String save(WorkflowSpec spec, Map<String, Object> result, Instant startedAt)
            throws IOException {
        String runId = UUID.randomUUID().toString();
        Path directory = root.resolve(runId);
        Files.createDirectories(directory);
        byte[] workflow = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(spec);
        Files.write(directory.resolve("workflow.json"), workflow);

        Map<String, Object> record = new LinkedHashMap<>();
        record.put("id", runId);
        record.put("name", spec.name());
        record.put("startedAt", startedAt.toString());
        record.put("finishedAt", Instant.now().toString());
        record.put("workflowHash", sha256(workflow));
        record.putAll(result);
        record.put("id", runId);
        record.put("name", spec.name());
        JSON.writerWithDefaultPrettyPrinter()
                .writeValue(directory.resolve("run.json").toFile(), record);
        return runId;
    }

    /**
     * Lists persisted runs, newest first.
     *
     * @param workflowName optional workflow name filter
     * @param limit maximum number of summaries
     * @return matching run summaries
     * @throws IOException when the run directory cannot be read
     */
    public List<WorkflowRunSummary> list(String workflowName, int limit) throws IOException {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        List<WorkflowRunSummary> summaries = new ArrayList<>();
        try (var paths = Files.list(root)) {
            for (Path directory : paths.filter(Files::isDirectory).toList()) {
                Path file = directory.resolve("run.json");
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                try {
                    JsonNode node = JSON.readTree(file.toFile());
                    String name = node.path("name").asText("");
                    if (workflowName != null && !workflowName.isBlank()
                            && !workflowName.equals(name)) {
                        continue;
                    }
                    summaries.add(new WorkflowRunSummary(
                            node.path("id").asText(directory.getFileName().toString()),
                            name,
                            node.path("startedAt").asText(""),
                            node.path("finishedAt").asText(""),
                            node.path("workflowHash").asText(""),
                            node.path("total").asLong(0),
                            node.path("succeeded").asLong(0),
                            node.path("failed").asLong(0),
                            node.path("skipped").asLong(0),
                            node.path("seeded").asLong(0),
                            node.hasNonNull("startedFrom")
                                    ? node.path("startedFrom").asText()
                                    : null,
                            node.path("cancelled").asBoolean(false),
                            node.has("steps")
                                    ? JSON.convertValue(node.path("steps"), STEPS)
                                    : List.of()
                    ));
                } catch (Exception ignored) {
                    // A malformed historical record must not hide the remaining runs.
                }
            }
        }
        summaries.sort(Comparator.comparing(WorkflowRunSummary::finishedAt).reversed());
        int maximum = limit <= 0 ? 20 : limit;
        return summaries.size() <= maximum
                ? List.copyOf(summaries)
                : List.copyOf(summaries.subList(0, maximum));
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            return Integer.toHexString(new String(bytes, StandardCharsets.UTF_8).hashCode());
        }
    }
}
