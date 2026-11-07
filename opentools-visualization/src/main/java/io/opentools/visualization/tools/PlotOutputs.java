package io.opentools.visualization.tools;

import io.opentools.api.tool.OutputPort;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Shared output ports for plot tools.
 */
public final class PlotOutputs {
    private PlotOutputs() {
    }

    /**
     * Ports shared by every plotting tool: the serializable plot model, optional
     * image exports, and optional processed tabular data.
     */
    public static final List<OutputPort> PORTS = List.of(
            OutputPort.primary("model", "Serializable plot model",
                    "application/vnd.opentools.plot+json"),
            OutputPort.optional("svg", "SVG plot", "image/svg+xml"),
            OutputPort.optional("png", "PNG plot", "image/png"),
            OutputPort.optional("pdf", "PDF plot", "application/pdf"),
            OutputPort.optional("data", "Processed plot data", "text/tab-separated-values")
    );

    /**
     * Returns the shared plot ports followed by tool-specific extras.
     *
     * @param extras additional ports
     * @return immutable port list
     */
    public static List<OutputPort> with(OutputPort... extras) {
        List<OutputPort> ports = new ArrayList<>(PORTS);
        if (extras != null) {
            for (OutputPort extra : extras) {
                if (extra != null) {
                    ports.add(extra);
                }
            }
        }
        return List.copyOf(ports);
    }

    /**
     * Resolves the port for an exported image by its file name.
     *
     * @param path image path
     * @return port identifier
     */
    public static String imagePort(java.nio.file.Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".svg")) return "svg";
        if (name.endsWith(".png")) return "png";
        if (name.endsWith(".pdf")) return "pdf";
        return "png";
    }
}
