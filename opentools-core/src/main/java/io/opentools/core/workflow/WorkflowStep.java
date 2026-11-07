package io.opentools.core.workflow;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One step in a workflow.
 *
 * @param id unique step identifier
 * @param toolId tool to run
 * @param parameters tool parameters, which may contain structured output references
 * @param dependsOn explicit ordering dependencies; data references add more dependencies
 */
public record WorkflowStep(
        String id,
        String toolId,
        Map<String, Object> parameters,
        List<String> dependsOn
) {
    /**
     * Creates a workflow step.
     *
     * @param id unique step identifier
     * @param toolId tool to run
     * @param parameters tool parameters
     * @param dependsOn explicit ordering dependencies
     */
    public WorkflowStep {
        parameters = parameters == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(parameters));
        dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
    }
}
