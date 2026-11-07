package io.opentools.core.workflow;

import com.fasterxml.jackson.annotation.JsonInclude;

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
 * @param retry number of automatic retries after a failed execution
 * @param timeoutSeconds optional per-step timeout; {@code null} uses one hour
 * @param continueOnError optional per-step override of the workflow failure policy
 * @param when optional lightweight condition evaluated before execution
 */
@JsonInclude(JsonInclude.Include.NON_DEFAULT)
public record WorkflowStep(
        String id,
        String toolId,
        Map<String, Object> parameters,
        List<String> dependsOn,
        int retry,
        Integer timeoutSeconds,
        Boolean continueOnError,
        Map<String, Object> when
) {
    /**
     * Creates a step with default execution policy and no condition.
     *
     * @param id unique step identifier
     * @param toolId tool to run
     * @param parameters tool parameters
     * @param dependsOn explicit ordering dependencies
     */
    public WorkflowStep(
            String id,
            String toolId,
            Map<String, Object> parameters,
            List<String> dependsOn
    ) {
        this(id, toolId, parameters, dependsOn, 0, null, null, null);
    }

    /**
     * Creates a workflow step.
     *
     * @param id unique step identifier
     * @param toolId tool to run
     * @param parameters tool parameters
     * @param dependsOn explicit ordering dependencies
     * @param retry number of automatic retries
     * @param timeoutSeconds optional per-step timeout
     * @param continueOnError optional per-step failure policy
     * @param when optional lightweight condition
     */
    public WorkflowStep {
        parameters = parameters == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(parameters));
        dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
        retry = Math.max(0, retry);
        timeoutSeconds = timeoutSeconds == null || timeoutSeconds <= 0 ? null : timeoutSeconds;
        when = when == null
                ? null
                : Collections.unmodifiableMap(new LinkedHashMap<>(when));
    }
}
