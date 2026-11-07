package io.opentools.ui;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;

final class WorkflowExamplesTest {
    @Test
    void everyExampleIsNamedAndValidWorkflowJson() throws Exception {
        ObjectMapper json = new ObjectMapper();
        for (WorkflowExamples.Example example : WorkflowExamples.all()) {
            assertFalse(example.name().isBlank());
            WorkflowPanel.WorkflowSpec spec =
                    json.readValue(example.json(), WorkflowPanel.WorkflowSpec.class);
            assertFalse(spec.steps().isEmpty());
            assertFalse(spec.name().isBlank());
        }
    }
}
