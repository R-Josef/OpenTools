package io.opentools.examples.plugin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ExamplePluginOutputTest {
    @Test
    void helloDeclaresOneWorkflowOutput() {
        assertEquals(1, new HelloTool().descriptor().outputs().size());
        assertEquals("out", new HelloTool().descriptor().outputs().get(0).id());
    }

    @Test
    void interactiveCoinRunnerDoesNotDeclareWorkflowOutputs() {
        assertTrue(new CoinRunnerTool().descriptor().outputs().isEmpty());
    }
}
