package io.opentools.mcp;

import io.opentools.api.tool.InteractiveOpenTool;
import io.opentools.api.tool.OpenTool;
import io.opentools.api.tool.ToolDescriptor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ToolOutputRegistrationTest {
    @TempDir
    Path tempDir;

    @Test
    void allBuiltInToolsDeclareOutputsExceptInteractiveTools() throws Exception {
        Path project = tempDir.resolve("project");
        Files.createDirectories(project);
        try (AutomationRuntime runtime = AutomationRuntime.open(project, tempDir, List.of())) {
            for (ToolDescriptor descriptor : runtime.registry().list()) {
                OpenTool tool = runtime.registry().find(descriptor.id()).orElseThrow();
                if (tool instanceof InteractiveOpenTool) {
                    assertTrue(descriptor.outputs().isEmpty(),
                            "Interactive tool should not declare workflow outputs: " + descriptor.id());
                } else {
                    assertFalse(descriptor.outputs().isEmpty(),
                            "Tool should declare at least one output: " + descriptor.id());
                }
            }
        }
    }
}
