package io.opentools.core.workflow;

/**
 * One workflow validation problem.
 *
 * @param stepId affected step, or an empty string for a workflow-wide problem
 * @param code stable error code
 * @param message readable message
 * @param suggestion actionable suggestion
 */
public record WorkflowProblem(String stepId, String code, String message, String suggestion) {
    /**
     * Creates a workflow problem.
     *
     * @param stepId affected step, or an empty string
     * @param code stable error code
     * @param message readable message
     * @param suggestion actionable suggestion
     */
    public WorkflowProblem {
        stepId = stepId == null ? "" : stepId;
        code = code == null || code.isBlank() ? "WORKFLOW_INVALID" : code;
        message = message == null ? "" : message;
        suggestion = suggestion == null ? "" : suggestion;
    }
}
