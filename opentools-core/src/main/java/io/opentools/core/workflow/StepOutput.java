package io.opentools.core.workflow;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The resolved outputs and metrics of one successful step.
 *
 * @param runId run identifier
 * @param outputs outputs keyed by port identifier
 * @param metrics result metrics
 */
public record StepOutput(
        String runId,
        Map<String, OutputValue> outputs,
        Map<String, Object> metrics
) {
    /**
     * Creates a step output.
     *
     * @param runId run identifier
     * @param outputs outputs keyed by port identifier
     * @param metrics result metrics
     */
    public StepOutput {
        runId = runId == null ? "" : runId;
        outputs = outputs == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(outputs));
        metrics = metrics == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(metrics));
    }
}
