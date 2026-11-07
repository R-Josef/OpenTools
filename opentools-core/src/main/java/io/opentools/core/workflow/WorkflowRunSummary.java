package io.opentools.core.workflow;

import java.util.List;
import java.util.Map;

/**
 * Summary of one persisted workflow run.
 *
 * @param runId workflow run identifier
 * @param name workflow name
 * @param startedAt ISO-8601 start time
 * @param finishedAt ISO-8601 finish time
 * @param workflowHash SHA-256 of the workflow snapshot
 * @param total number of steps in the executed subset
 * @param succeeded succeeded step count
 * @param failed failed step count
 * @param skipped skipped step count
 * @param seeded reused upstream step count
 * @param startedFrom first step, or {@code null} for a full run
 * @param cancelled whether the run was cancelled
 * @param steps per-step result maps
 */
public record WorkflowRunSummary(
        String runId,
        String name,
        String startedAt,
        String finishedAt,
        String workflowHash,
        long total,
        long succeeded,
        long failed,
        long skipped,
        long seeded,
        String startedFrom,
        boolean cancelled,
        List<Map<String, Object>> steps
) {
    /**
     * Creates a summary.
     *
     * @param runId workflow run identifier
     * @param name workflow name
     * @param startedAt ISO-8601 start time
     * @param finishedAt ISO-8601 finish time
     * @param workflowHash SHA-256 of the workflow snapshot
     * @param total number of steps in the executed subset
     * @param succeeded succeeded step count
     * @param failed failed step count
     * @param skipped skipped step count
     * @param seeded reused upstream step count
     * @param startedFrom first step, or {@code null} for a full run
     * @param cancelled whether the run was cancelled
     * @param steps per-step result maps
     */
    public WorkflowRunSummary {
        steps = steps == null ? List.of() : List.copyOf(steps);
    }
}
