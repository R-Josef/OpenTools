package io.opentools.core.workflow;

/**
 * Structured workflow failure with a stable code and an actionable suggestion.
 */
public final class WorkflowException extends RuntimeException {
    private final String code;
    private final String suggestion;

    /**
     * Creates a workflow exception.
     *
     * @param code stable error code
     * @param message readable message
     * @param suggestion actionable suggestion
     */
    public WorkflowException(String code, String message, String suggestion) {
        super(message);
        this.code = code == null || code.isBlank() ? "WORKFLOW_FAILED" : code;
        this.suggestion = suggestion == null ? "" : suggestion;
    }

    /**
     * Returns the stable error code.
     *
     * @return error code
     */
    public String code() {
        return code;
    }

    /**
     * Returns the actionable suggestion.
     *
     * @return suggestion
     */
    public String suggestion() {
        return suggestion;
    }
}
