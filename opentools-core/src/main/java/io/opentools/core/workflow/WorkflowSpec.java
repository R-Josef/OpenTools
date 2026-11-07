package io.opentools.core.workflow;

import java.util.List;

/**
 * A dependency-ordered workflow definition.
 *
 * @param name workflow name
 * @param continueOnError whether independent steps continue after a failure
 * @param steps workflow steps
 */
public record WorkflowSpec(String name, boolean continueOnError, List<WorkflowStep> steps) {
    /**
     * Creates a workflow definition.
     *
     * @param name workflow name
     * @param continueOnError whether independent steps continue after a failure
     * @param steps workflow steps
     */
    public WorkflowSpec {
        name = name == null || name.isBlank() ? "workflow" : name;
        steps = steps == null ? List.of() : List.copyOf(steps);
    }
}
