package io.opentools.visualization.tools;

import io.opentools.api.tool.CancellationToken;
import io.opentools.api.tool.OpenTool;
import io.opentools.api.tool.OpenToolException;
import io.opentools.api.tool.ToolExecutionContext;
import io.opentools.api.tool.ToolResult;
import io.opentools.api.tool.ToolParameter;
import io.opentools.core.tool.ToolRegistry;
import io.opentools.api.tool.ToolRequest;
import io.opentools.visualization.BuiltInVisualizations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ExpressionPlotToolsTest {
    @TempDir
    Path tempDir;

    @Test
    void rendersPcaVolcanoBoxViolinBarAndCorrelation() throws Exception {
        Path pca = tempDir.resolve("pca.tsv");
        Files.writeString(pca, """
                sample	group	PC1	PC2	variance_explained
                S1	A	-1.2	0.2	60
                S2	A	-0.8	-0.1	60
                S3	B	1.0	0.3	60
                """);
        ToolResult pcaResult = run("plot.pca", Map.of(
                "input", pca,
                "output", tempDir.resolve("pca-plot")
        ));
        assertEquals(2, pcaResult.metrics().get("series"));
        assertTrue(Files.size(tempDir.resolve("pca-plot.png")) > 0);

        Path volcano = tempDir.resolve("volcano.tsv");
        Files.writeString(volcano, """
                gene	log2FoldChange	padj
                g1	2.0	0.001
                g2	-2.5	0.01
                g3	0.2	0.5
                """);
        run("plot.volcano", Map.of(
                "input", volcano,
                "output", tempDir.resolve("volcano-plot")
        ));
        assertTrue(Files.isRegularFile(tempDir.resolve("volcano-plot.processed.tsv")));

        Path tidy = tempDir.resolve("tidy.tsv");
        Files.writeString(tidy, """
                gene	sample	group	value
                g1	S1	A	1.0
                g1	S2	A	1.2
                g2	S3	B	2.0
                g2	S4	B	2.4
                """);
        run("plot.box", Map.of("input", tidy, "output", tempDir.resolve("box-plot")));
        run("plot.violin", Map.of("input", tidy, "output", tempDir.resolve("violin-plot")));
        assertTrue(Files.isRegularFile(tempDir.resolve("box-plot.png")));
        assertTrue(Files.isRegularFile(tempDir.resolve("violin-plot.png")));

        Path bars = tempDir.resolve("bars.tsv");
        Files.writeString(bars, "category\tvalue\nA\t3\nB\t5\nC\t2\n");
        run("plot.bar", Map.of("input", bars, "output", tempDir.resolve("bar-plot")));
        assertTrue(Files.isRegularFile(tempDir.resolve("bar-plot.png")));

        Path correlation = tempDir.resolve("correlation.tsv");
        Files.writeString(correlation, "sample\tS1\tS2\nS1\t1\t0.8\nS2\t0.8\t1\n");
        run("plot.correlation", Map.of(
                "input", correlation,
                "output", tempDir.resolve("correlation-plot")
        ));
        assertTrue(Files.isRegularFile(tempDir.resolve("correlation-plot.png")));
    }

    @Test
    void rendersEnrichmentBarAndBubblePlots() throws Exception {
        Path enrichment = tempDir.resolve("enrichment.tsv");
        Files.writeString(enrichment, """
                term	hits	term_size	background_size	target_size	p_value	adjusted_p_value	fold_enrichment	genes
                GO:1	8	20	100	15	0.001	0.01	2.7	g1,g2,g3
                GO:2	3	10	100	15	0.02	0.08	2.0	g1,g4
                GO:3	2	30	100	15	0.10	0.20	0.4	g5,g6
                """);
        run("plot.enrichment-bar", Map.of(
                "input", enrichment,
                "output", tempDir.resolve("enrichment-bar")
        ));
        run("plot.enrichment-bubble", Map.of(
                "input", enrichment,
                "output", tempDir.resolve("enrichment-bubble")
        ));
        assertTrue(Files.isRegularFile(tempDir.resolve("enrichment-bar.png")));
        assertTrue(Files.isRegularFile(tempDir.resolve("enrichment-bubble.png")));
    }

    @Test
    void rendersSummaryBarPlotWithErrorBarsPointsAndSignificance() throws Exception {
        Path tidy = tempDir.resolve("summary.tsv");
        Files.writeString(tidy, """
                group	value
                WT	12
                WT	13
                WT	11
                WT	14
                OE	22
                OE	21
                OE	26
                OE	24
                """);
        ToolResult result = run("plot.bar-summary", Map.of(
                "input", tidy,
                "exportFormats", "PNG_SVG_PDF",
                "output", tempDir.resolve("summary-bar")
        ));
        assertEquals(2, result.metrics().get("groups"));
        assertEquals(1, result.metrics().get("comparisons"));
        assertEquals("SD", result.metrics().get("errorBar"));
        assertTrue(Files.isRegularFile(tempDir.resolve("summary-bar.png")));
        assertTrue(Files.isRegularFile(tempDir.resolve("summary-bar.svg")));
        assertTrue(Files.isRegularFile(tempDir.resolve("summary-bar.stats.tsv")));
        assertTrue(Files.isRegularFile(tempDir.resolve("summary-bar.comparisons.tsv")));

        List<String> summaryRows = Files.readAllLines(tempDir.resolve("summary-bar.stats.tsv"));
        assertEquals(3, summaryRows.size());
        String[] summaryFields = summaryRows.get(1).split("\\t");
        assertEquals("WT", summaryFields[0]);
        assertEquals("4", summaryFields[1]);
        assertEquals(12.5, Double.parseDouble(summaryFields[2]), 1e-9);
        String comparisonText = Files.readString(tempDir.resolve("summary-bar.comparisons.tsv"));
        assertTrue(comparisonText.contains("WELCH_T"));
        assertTrue(comparisonText.contains("adjusted_p_value"));
        String svg = Files.readString(tempDir.resolve("summary-bar.svg"));
        assertTrue(svg.contains("WT"));
        assertTrue(svg.contains("***"), "significance bracket label should be rendered");
        assertFalse(svg.contains("rotate(-35"), "short category labels stay horizontal");
        assertTrue(svg.contains("#1F6F78"));
        assertTrue(svg.contains("#D47A43"));
        var image = javax.imageio.ImageIO.read(tempDir.resolve("summary-bar.png").toFile());
        assertEquals(720, image.getWidth());
        assertEquals(640, image.getHeight());
        String summaryJson = Files.readString(tempDir.resolve("summary-bar.plot.json"));
        assertTrue(summaryJson.contains("\"yLabel\" : \"value\""),
                "value column name becomes the Y axis title");
        assertTrue(summaryJson.contains("\"barWidth\" : 0.6666"),
                "default gap is 50% of the bar width, so bars take two thirds of the slot");

        run("plot.bar-summary", Map.of(
                "input", tidy,
                "colorMode", "GRAYSCALE",
                "exportFormats", "PNG_SVG",
                "output", tempDir.resolve("summary-bar-gray")
        ));
        String graySvg = Files.readString(tempDir.resolve("summary-bar-gray.svg"));
        assertTrue(graySvg.contains("#CFCFCF"), "grayscale mode uses gray fills");

        ToolResult plain = run("plot.bar-summary", Map.of(
                "input", tidy,
                "errorBar", "NONE",
                "test", "NONE",
                "output", tempDir.resolve("summary-bar-plain")
        ));
        assertEquals(0, plain.metrics().get("comparisons"));

        Path longLabels = tempDir.resolve("long-labels.tsv");
        Files.writeString(longLabels, """
                group	value
                Wild type control	10
                Wild type control	11
                Wild type control	12
                Overexpression line	20
                Overexpression line	21
                Overexpression line	22
                Knockout mutant	13
                Knockout mutant	14
                Knockout mutant	15
                Rescue construct	17
                Rescue construct	18
                Rescue construct	19
                Heat stress	9
                Heat stress	10
                Heat stress	11
                Cold stress	16
                Cold stress	17
                Cold stress	18
                """);
        run("plot.bar-summary", Map.of(
                "input", longLabels,
                "exportFormats", "PNG_SVG",
                "output", tempDir.resolve("summary-long")
        ));
        String longSvg = Files.readString(tempDir.resolve("summary-long.svg"));
        assertTrue(longSvg.contains("rotate(-35"), "long category labels rotate");

        Path single = tempDir.resolve("single-replicate.tsv");
        Files.writeString(single, "group\tvalue\nA\t1\nB\t2\n");
        assertThrows(OpenToolException.class, () -> run("plot.bar-summary", Map.of(
                "input", single,
                "output", tempDir.resolve("summary-bar-single")
        )));
    }

    @Test
    void reusesGroupedRenderingForBoxAndViolin() throws Exception {
        Path tidy = tempDir.resolve("groups3.tsv");
        Files.writeString(tidy, """
                group	value
                A	10
                A	11
                A	12
                B	30
                B	31
                B	32
                C	10.5
                C	11
                C	12.5
                """);
        for (String tool : List.of("plot.box", "plot.violin")) {
            String name = tool.substring("plot.".length());
            ToolResult result = run(tool, Map.of(
                    "input", tidy,
                    "exportFormats", "PNG_SVG",
                    "output", tempDir.resolve(name + "-grouped")
            ));
            assertTrue(Files.isRegularFile(tempDir.resolve(name + "-grouped.png")));
            String svg = Files.readString(tempDir.resolve(name + "-grouped.svg"));
            assertTrue(svg.contains("***"), tool + " draws significance brackets");
            assertTrue(svg.contains(">ns<"), tool + " keeps non-significant brackets by default");
            assertTrue(svg.contains("<circle"), tool + " overlays raw observations");
            assertEquals(2, result.metrics().get("comparisons"));
        }

        ToolResult filtered = run("plot.box", Map.of(
                "input", tidy,
                "onlySignificant", true,
                "exportFormats", "PNG_SVG",
                "output", tempDir.resolve("box-significant")
        ));
        String filteredSvg = Files.readString(tempDir.resolve("box-significant.svg"));
        assertFalse(filteredSvg.contains(">ns<"), "only significant comparisons are drawn");
        assertEquals(1, filtered.metrics().get("annotated"));

        ToolResult summaryFiltered = run("plot.bar-summary", Map.of(
                "input", tidy,
                "onlySignificant", true,
                "exportFormats", "PNG_SVG",
                "output", tempDir.resolve("summary-significant")
        ));
        assertFalse(Files.readString(tempDir.resolve("summary-significant.svg")).contains(">ns<"));
        assertEquals(1, summaryFiltered.metrics().get("annotated"));
        assertEquals(2, summaryFiltered.metrics().get("comparisons"));
    }

    @Test
    void controlsXAxisTitleAndShowsLongLabelsInFull() throws Exception {
        Path tidy = tempDir.resolve("axis-long.tsv");
        Files.writeString(tidy, """
                group	value
                35S::empty + proAsa5G03190::LUC	0.038
                35S::empty + proAsa5G03190::LUC	0.033
                35S::empty + proAsa5G03190::LUC	0.040
                35S::Asa2G03034 + proAsa5G03190::LUC	0.034
                35S::Asa2G03034 + proAsa5G03190::LUC	0.032
                35S::Asa2G03034 + proAsa5G03190::LUC	0.044
                35S::Asa3G03410 + proAsa5G03190::LUC	0.056
                35S::Asa3G03410 + proAsa5G03190::LUC	0.041
                35S::Asa3G03410 + proAsa5G03190::LUC	0.060
                """);
        run("plot.bar-summary", Map.of(
                "input", tidy,
                "exportFormats", "PNG_SVG",
                "output", tempDir.resolve("axis-default")
        ));
        String defaultSvg = Files.readString(tempDir.resolve("axis-default.svg"));
        assertTrue(defaultSvg.contains(">group<"), "blank X title falls back to the column name");
        assertTrue(defaultSvg.contains("rotate(-35"), "long labels are rotated");
        assertTrue(defaultSvg.contains("35S::empty"), "long labels keep their text");
        assertFalse(defaultSvg.contains("35S::empty + proAs..."), "labels are not truncated");

        run("plot.bar-summary", Map.of(
                "input", tidy,
                "xLabel", "Treatment",
                "exportFormats", "PNG_SVG",
                "output", tempDir.resolve("axis-custom")
        ));
        assertTrue(Files.readString(tempDir.resolve("axis-custom.svg")).contains(">Treatment<"));

        run("plot.bar-summary", Map.of(
                "input", tidy,
                "showXAxisTitle", false,
                "exportFormats", "PNG_SVG",
                "output", tempDir.resolve("axis-hidden")
        ));
        assertFalse(Files.readString(tempDir.resolve("axis-hidden.svg")).contains(">group<"),
                "X axis title can be hidden");

        run("plot.box", Map.of(
                "input", tidy,
                "exportFormats", "PNG_SVG",
                "output", tempDir.resolve("axis-box")
        ));
        assertTrue(Files.readString(tempDir.resolve("axis-box.svg")).contains("rotate(-35"));
    }

    @Test
    void rendersTreeCollinearityAndDotPlot() throws Exception {
        Path tree = tempDir.resolve("tree.nwk");
        Files.writeString(tree, "((A:1,B:1):1,C:2)Root;\n");
        run("tree.render", Map.of("input", tree, "output", tempDir.resolve("tree-plot")));
        assertTrue(Files.isRegularFile(tempDir.resolve("tree-plot.png")));

        Path collinearity = tempDir.resolve("collinearity.tsv");
        Files.writeString(collinearity, """
                block	block_score	gene_a	gene_b	pair_index
                1	100	geneA	geneX	0
                1	100	geneB	geneY	1
                2	80	geneC	geneZ	0
                """);
        Path annotationA = tempDir.resolve("collinearity-a.gff3");
        Files.writeString(annotationA, """
                ##gff-version 3
                chr1	test	gene	1	100	.	+	.	ID=geneA
                chr1	test	gene	200	300	.	+	.	ID=geneB
                chr1	test	gene	400	500	.	+	.	ID=geneC
                """);
        Path annotationB = tempDir.resolve("collinearity-b.gff3");
        Files.writeString(annotationB, """
                ##gff-version 3
                chr1	test	gene	1	100	.	+	.	ID=geneX
                chr1	test	gene	200	300	.	+	.	ID=geneY
                chr1	test	gene	400	500	.	+	.	ID=geneZ
                """);
        run("plot.collinearity", Map.of(
                "input", collinearity,
                "annotationA", annotationA,
                "annotationB", annotationB,
                "blockColumn", "block",
                "geneAColumn", "gene_a",
                "geneBColumn", "gene_b",
                "maxBlocks", 20,
                "output", tempDir.resolve("collinearity-plot")));
        assertTrue(Files.isRegularFile(tempDir.resolve("collinearity-plot.png")));

        Path points = tempDir.resolve("points.tsv");
        Files.writeString(points, "x\ty\tgroup\n1\t2\tA\n2\t3\tA\n4\t1\tB\n");
        run("plot.dotplot", Map.of(
                "input", points, "groupColumn", "group", "output", tempDir.resolve("dotplot")));
        assertTrue(Files.isRegularFile(tempDir.resolve("dotplot.png")));
    }

    @Test
    void rendersAdvancedVisualizations() throws Exception {
        Path logo = tempDir.resolve("logo.tsv");
        Files.writeString(logo, """
                position	A	C	G	T
                1	0.8	0.1	0.05	0.05
                2	0.1	0.7	0.1	0.1
                """);
        run("plot.seqlogo", Map.of("input", logo, "output", tempDir.resolve("logo")));
        assertTrue(Files.isRegularFile(tempDir.resolve("logo.png")));

        Path gff = tempDir.resolve("genes.gff3");
        Files.writeString(gff, """
                ##gff-version 3
                chr1	test	gene	1	10	.	+	.	ID=g1
                chr1	test	gene	20	40	.	-	.	ID=g2
                """);
        run("plot.gene-location", Map.of("input", gff, "output", tempDir.resolve("genes")));
        assertTrue(Files.isRegularFile(tempDir.resolve("genes.png")));

        Path domains = tempDir.resolve("domains.tsv");
        Files.writeString(domains, "protein\tdomain\tstart\tend\np1\tKinase\t5\t30\np2\tRRM\t10\t25\n");
        run("plot.domain", Map.of("input", domains, "output", tempDir.resolve("domains")));
        assertTrue(Files.isRegularFile(tempDir.resolve("domains.png")));

        Path motifs = tempDir.resolve("motifs.tsv");
        Files.writeString(motifs, "seq_id\tmotif\tstart\ns1\tM1\t10\ns1\tM2\t30\n");
        run("plot.motif", Map.of("input", motifs, "output", tempDir.resolve("motifs")));
        assertTrue(Files.isRegularFile(tempDir.resolve("motifs.png")));

        Path circos = tempDir.resolve("circos.tsv");
        Files.writeString(circos, "seq_id\tstart\tend\tlabel\nchr1\t1\t100\tg1\nchr2\t10\t80\tg2\n");
        run("plot.circos", Map.of("input", circos, "output", tempDir.resolve("circos")));
        assertTrue(Files.isRegularFile(tempDir.resolve("circos.png")));

        Path expression = tempDir.resolve("efp.tsv");
        Files.writeString(expression, "gene\troot\tleaf\tflower\ng1\t1\t4\t2\ng2\t2\t3\t1\n");
        run("plot.efp", Map.of("input", expression, "output", tempDir.resolve("efp")));
        assertTrue(Files.isRegularFile(tempDir.resolve("efp.png")));
    }

    private ToolResult run(String id, Map<String, Object> supplied) throws Exception {
        ToolRegistry registry = new ToolRegistry();
        BuiltInVisualizations.register(registry);
        OpenTool tool = registry.find(id).orElseThrow();
        Map<String, Object> parameters = new LinkedHashMap<>();
        for (ToolParameter parameter : tool.descriptor().parameters()) {
            if (parameter.defaultValue() != null) {
                parameters.put(parameter.id(), parameter.defaultValue());
            }
        }
        parameters.put("exportFormats", "PNG");
        parameters.putAll(supplied);
        ToolRequest request = new ToolRequest(id, parameters);
        var validation = tool.validate(request);
        assertTrue(validation.valid(), validation.issues().toString());
        Path output = Files.createDirectories(tempDir.resolve("out"));
        return tool.execute(request, new ToolExecutionContext("plots", tempDir, output, output,
                ignored -> { }, ignored -> { }, new CancellationToken()));
    }
}
