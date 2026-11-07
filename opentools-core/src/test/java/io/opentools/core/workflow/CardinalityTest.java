package io.opentools.core.workflow;

import io.opentools.api.tool.Cardinality;
import io.opentools.api.tool.OutputPort;
import io.opentools.api.tool.ToolDescriptor;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CardinalityTest {
    @Test
    void describesRequiredAndOptionalBounds() {
        assertTrue(Cardinality.SINGLE.requiresArtifact());
        assertFalse(Cardinality.SINGLE.allowsMultiple());
        assertFalse(Cardinality.OPTIONAL_SINGLE.requiresArtifact());
        assertFalse(Cardinality.OPTIONAL_SINGLE.allowsMultiple());
        assertTrue(Cardinality.MULTIPLE.requiresArtifact());
        assertTrue(Cardinality.MULTIPLE.allowsMultiple());
        assertFalse(Cardinality.OPTIONAL_MULTIPLE.requiresArtifact());
        assertTrue(Cardinality.OPTIONAL_MULTIPLE.allowsMultiple());
    }

    @Test
    void factoriesUseTheExpectedCardinality() {
        assertEquals(Cardinality.SINGLE, OutputPort.single("a", "A", "text/plain").cardinality());
        assertEquals(Cardinality.OPTIONAL_SINGLE, OutputPort.optional("b", "B", "text/plain").cardinality());
        assertEquals(Cardinality.MULTIPLE, OutputPort.multiple("c", "C", "text/plain").cardinality());
        assertEquals(Cardinality.OPTIONAL_MULTIPLE,
                OutputPort.optionalMultiple("d", "D", "text/plain").cardinality());
    }

    @Test
    void undeclaredPluginOutputsFallBackToOptionalSingle() {
        ToolDescriptor descriptor = new ToolDescriptor(
                "test.undeclared",
                "Undeclared",
                "No outputs declared.",
                "Test",
                List.of(),
                List.of("Text"),
                List.of("Text"),
                "1.0.0",
                List.of()
        );
        assertEquals(1, descriptor.outputs().size());
        assertEquals("out", descriptor.outputs().get(0).id());
        assertEquals(Cardinality.OPTIONAL_SINGLE, descriptor.outputs().get(0).cardinality());
    }
}
