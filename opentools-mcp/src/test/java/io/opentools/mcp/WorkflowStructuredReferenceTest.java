package io.opentools.mcp;

import io.opentools.api.tool.AbstractOpenTool;
import io.opentools.api.tool.OutputArtifact;
import io.opentools.api.tool.ResultTable;
import io.opentools.api.tool.ToolDescriptor;
import io.opentools.api.tool.ToolExecutionContext;
import io.opentools.api.tool.ToolParameter;
import io.opentools.api.tool.ToolRequest;
import io.opentools.api.tool.ToolResult;
import io.opentools.core.workflow.StepOutput;
import io.opentools.core.workflow.WorkflowRunner;
import io.opentools.core.workflow.WorkflowSpec;
import io.opentools.core.workflow.WorkflowStep;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class WorkflowStructuredReferenceTest {
    @TempDir
    Path tempDir;

    @Test
    void runsReferencesAndMetricTypesWithoutExplicitDependsOn() throws Exception {
        Path project = tempDir.resolve("project");
        Files.createDirectories(project);
        Path fasta = project.resolve("sample.fa");
        Files.writeString(fasta, ">seq1\nACGT\n>seq2\nTGCA\n");

        try (AutomationRuntime runtime = AutomationRuntime.open(project, tempDir, List.of())) {
            WorkflowSpec spec = new WorkflowSpec("refs", false, List.of(
                    new WorkflowStep("stats", "fasta.stats",
                            Map.of("input", fasta.toString()), List.of()),
                    new WorkflowStep("split", "fasta.split",
                            Map.of(
                                    "input", fasta.toString(),
                                    "recordsPerFile", Map.of("$metric", "stats.sequences")),
                            List.of()),
                    new WorkflowStep("preview", "table.preview",
                            Map.of("input", Map.of("$output", "split.parts", "index", 0)),
                            List.of())
            ));
            Map<String, Object> result = runtime.toolAutomation().runWorkflow(spec);

            assertEquals(3, ((Number) result.get("succeeded")).intValue());
            assertEquals(0, ((Number) result.get("failed")).intValue());
            List<?> steps = (List<?>) result.get("steps");
            Map<?, ?> split = (Map<?, ?>) steps.get(1);
            Map<?, ?> outputs = (Map<?, ?>) split.get("outputs");
            assertTrue(outputs.containsKey("parts"));
        }
    }

    @Test
    void persistsWorkflowRunHistory() throws Exception {
        Path project = tempDir.resolve("project-history");
        Files.createDirectories(project);
        Path fasta = project.resolve("sample.fa");
        Files.writeString(fasta, ">seq1\nACGT\n");

        try (AutomationRuntime runtime = AutomationRuntime.open(project, tempDir, List.of())) {
            WorkflowSpec spec = new WorkflowSpec("persist", false, List.of(
                    new WorkflowStep("stats", "fasta.stats",
                            Map.of("input", fasta.toString()), List.of())
            ));
            Map<String, Object> result = runtime.toolAutomation().runWorkflow(spec);
            assertTrue(result.get("workflowRunId") != null);

            List<io.opentools.core.workflow.WorkflowRunSummary> runs =
                    new io.opentools.core.workflow.WorkflowRunStore(runtime.project())
                            .list("persist", 10);
            assertEquals(1, runs.size());
            assertEquals(1, runs.get(0).succeeded());
            assertEquals(0, runs.get(0).failed());
            assertTrue(runs.get(0).workflowHash().length() == 64);
        }
    }

    @Test
    void runsIndependentStepsInParallel() throws Exception {
        Path project = tempDir.resolve("project-parallel");
        Files.createDirectories(project);
        try (AutomationRuntime runtime = AutomationRuntime.open(project, tempDir, List.of())) {
            ParallelTool tool = new ParallelTool();
            runtime.registry().register(tool);
            WorkflowSpec spec = new WorkflowSpec("parallel", false, List.of(
                    new WorkflowStep("a", "test.parallel", Map.of(), List.of()),
                    new WorkflowStep("b", "test.parallel", Map.of(), List.of())
            ));
            Map<String, Object> result = runtime.toolAutomation().runWorkflow(spec);

            assertEquals(2, ((Number) result.get("succeeded")).intValue());
            assertEquals(0, tool.started.getCount());
        }
    }

    @Test
    void skipsStepsWhoseConditionIsFalse() throws Exception {
        Path project = tempDir.resolve("project-condition");
        Files.createDirectories(project);
        Path fasta = project.resolve("sample.fa");
        Files.writeString(fasta, ">seq1\nACGT\n>seq2\nTGCA\n");

        try (AutomationRuntime runtime = AutomationRuntime.open(project, tempDir, List.of())) {
            WorkflowSpec spec = new WorkflowSpec("condition", false, List.of(
                    new WorkflowStep("stats", "fasta.stats",
                            Map.of("input", fasta.toString()), List.of()),
                    new WorkflowStep("split", "fasta.split",
                            Map.of("input", fasta.toString(), "recordsPerFile", 1),
                            List.of(), 0, null, null,
                            Map.of("$metric", "stats.sequences", "gt", 5))
            ));
            Map<String, Object> result = runtime.toolAutomation().runWorkflow(spec);

            assertEquals(1, ((Number) result.get("succeeded")).intValue());
            assertEquals(1, ((Number) result.get("skipped")).intValue());
            Map<?, ?> split = (Map<?, ?>) ((List<?>) result.get("steps")).get(1);
            assertEquals("SKIPPED", split.get("status"));
            assertEquals("WORKFLOW_CONDITION_FALSE", split.get("errorCode"));
        }
    }

    @Test
    void retriesFailedExecution() throws Exception {
        Path project = tempDir.resolve("project-retry");
        Files.createDirectories(project);
        try (AutomationRuntime runtime = AutomationRuntime.open(project, tempDir, List.of())) {
            FlakyTool tool = new FlakyTool();
            runtime.registry().register(tool);
            WorkflowSpec spec = new WorkflowSpec("retry", false, List.of(
                    new WorkflowStep("flaky", "test.flaky", Map.of(), List.of(),
                            1, null, null, null)
            ));
            Map<String, Object> result = runtime.toolAutomation().runWorkflow(spec);

            assertEquals(1, ((Number) result.get("succeeded")).intValue());
            assertEquals(2, tool.attempts.get());
        }
    }

    @Test
    void runsFromSelectedStepWithSeededUpstreamOutput() throws Exception {
        Path project = tempDir.resolve("project-from");
        Files.createDirectories(project);
        Path fasta = project.resolve("sample.fa");
        Files.writeString(fasta, ">seq1\nACGT\n>seq2\nTGCA\n");

        try (AutomationRuntime runtime = AutomationRuntime.open(project, tempDir, List.of())) {
            WorkflowSpec spec = new WorkflowSpec("from", false, List.of(
                    new WorkflowStep("stats", "fasta.stats",
                            Map.of("input", fasta.toString()), List.of()),
                    new WorkflowStep("split", "fasta.split",
                            Map.of("input", fasta.toString(), "recordsPerFile", 1), List.of()),
                    new WorkflowStep("preview", "table.preview",
                            Map.of("input", Map.of("$output", "split.parts", "index", 0)), List.of())
            ));
            WorkflowRunner runner = new WorkflowRunner(
                    runtime.registry(), runtime.execution(), runtime.project());
            Map<String, Object> full = runner.run(spec, null, null);
            assertEquals(3, ((Number) full.get("succeeded")).intValue());
            Map<?, ?> stats = (Map<?, ?>) ((List<?>) full.get("steps")).get(0);
            String statsRunId = String.valueOf(stats.get("runId"));
            ToolDescriptor statsDescriptor = runtime.registry().find("fasta.stats")
                    .orElseThrow().descriptor();
            StepOutput seeded = runner.readStepOutput(statsRunId, statsDescriptor);

            Map<String, Object> partial = runner.run(
                    spec, null, null, Map.of("stats", seeded), "split");

            assertEquals(2, ((Number) partial.get("total")).intValue());
            assertEquals(2, ((Number) partial.get("succeeded")).intValue());
            assertEquals(1, ((Number) partial.get("seeded")).intValue());
            List<?> steps = (List<?>) partial.get("steps");
            assertEquals("split", ((Map<?, ?>) steps.get(0)).get("id"));
            assertEquals("preview", ((Map<?, ?>) steps.get(1)).get("id"));
        }
    }

    @Test
    void cancellationSkipsRemainingSteps() throws Exception {
        Path project = tempDir.resolve("project-cancel");
        Files.createDirectories(project);
        Path fasta = project.resolve("sample.fa");
        Files.writeString(fasta, ">seq1\nACGT\n");

        try (AutomationRuntime runtime = AutomationRuntime.open(project, tempDir, List.of())) {
            WorkflowRunner runner = new WorkflowRunner(
                    runtime.registry(), runtime.execution(), runtime.project());
            runner.cancel();
            Map<String, Object> result = runner.run(
                    new WorkflowSpec("cancel", false, List.of(
                            new WorkflowStep("stats", "fasta.stats",
                                    Map.of("input", fasta.toString()), List.of())
                    )),
                    null,
                    null
            );
            assertTrue(Boolean.TRUE.equals(result.get("cancelled")));
            assertEquals(0, ((Number) result.get("succeeded")).intValue());
            assertEquals(1, ((Number) result.get("skipped")).intValue());
        }
    }

    @Test
    void passesAllPartsToFilesParameter() throws Exception {
        Path project = tempDir.resolve("project-files");
        Files.createDirectories(project);
        Path fasta = project.resolve("sample.fa");
        Files.writeString(fasta, ">seq1\nACGT\n>seq2\nTGCA\n");

        try (AutomationRuntime runtime = AutomationRuntime.open(project, tempDir, List.of())) {
            runtime.registry().register(new FilesEchoTool());
            WorkflowSpec spec = new WorkflowSpec("files", false, List.of(
                    new WorkflowStep("split", "fasta.split",
                            Map.of("input", fasta.toString(), "recordsPerFile", 1), List.of()),
                    new WorkflowStep("echo", "test.files",
                            Map.of("reads", Map.of("$output", "split.parts")), List.of())
            ));
            Map<String, Object> result = runtime.toolAutomation().runWorkflow(spec);

            assertEquals(2, ((Number) result.get("succeeded")).intValue());
            List<?> steps = (List<?>) result.get("steps");
            Map<?, ?> echo = (Map<?, ?>) steps.get(1);
            Map<?, ?> outputs = (Map<?, ?>) echo.get("outputs");
            Map<?, ?> out = (Map<?, ?>) outputs.get("out");
            List<?> artifacts = (List<?>) out.get("artifacts");
            String content = Files.readString(Path.of(String.valueOf(((Map<?, ?>) artifacts.get(0)).get("path"))));
            assertEquals("2", content);
        }
    }

    @Test
    void rejectsUnknownOutputPortBeforeSubmittingAJob() throws Exception {
        Path project = tempDir.resolve("project-missing-port");
        Files.createDirectories(project);
        Path fasta = project.resolve("sample.fa");
        Files.writeString(fasta, ">seq1\nACGT\n");

        try (AutomationRuntime runtime = AutomationRuntime.open(project, tempDir, List.of())) {
            WorkflowSpec spec = new WorkflowSpec("bad", false, List.of(
                    new WorkflowStep("stats", "fasta.stats",
                            Map.of("input", fasta.toString()), List.of()),
                    new WorkflowStep("preview", "table.preview",
                            Map.of("input", Map.of("$output", "stats.missing")), List.of())
            ));
            assertTrue(WorkflowRunner.problems(spec, runtime.registry()).stream()
                    .anyMatch(problem -> "preview".equals(problem.stepId())
                            && "OUTPUT_PORT_UNKNOWN".equals(problem.code())));
            AutomationException error = assertThrows(AutomationException.class,
                    () -> runtime.toolAutomation().runWorkflow(spec));
            assertEquals("OUTPUT_PORT_UNKNOWN", error.code());
        }
    }

    private static final class ParallelTool extends AbstractOpenTool {
        private static final ToolDescriptor DESCRIPTOR = new ToolDescriptor(
                "test.parallel",
                "Parallel Test Tool",
                "Waits until both parallel instances have started.",
                "Test",
                List.of(),
                List.of("Any"),
                List.of("text/plain"),
                "1.0.0",
                List.of()
        );

        private final java.util.concurrent.CountDownLatch started =
                new java.util.concurrent.CountDownLatch(2);

        @Override
        public ToolDescriptor descriptor() {
            return DESCRIPTOR;
        }

        @Override
        public ToolResult execute(ToolRequest request, ToolExecutionContext context) throws Exception {
            started.countDown();
            if (!started.await(2, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new io.opentools.api.tool.OpenToolException(
                        "TEST_NOT_PARALLEL", "Independent steps did not start together.",
                        "Run independent steps concurrently.");
            }
            Path output = context.defaultOutputPath("parallel.txt");
            Files.writeString(output, "ok");
            return ToolResult.success("Parallel tool succeeded", "",
                    ResultTable.empty(), List.of(new OutputArtifact(output, "Result", "text/plain")));
        }
    }

    private static final class FlakyTool extends AbstractOpenTool {
        private static final ToolDescriptor DESCRIPTOR = new ToolDescriptor(
                "test.flaky",
                "Flaky Test Tool",
                "Fails once, then succeeds.",
                "Test",
                List.of(),
                List.of("Any"),
                List.of("text/plain"),
                "1.0.0",
                List.of()
        );

        private final java.util.concurrent.atomic.AtomicInteger attempts =
                new java.util.concurrent.atomic.AtomicInteger();

        @Override
        public ToolDescriptor descriptor() {
            return DESCRIPTOR;
        }

        @Override
        public ToolResult execute(ToolRequest request, ToolExecutionContext context) throws Exception {
            if (attempts.incrementAndGet() == 1) {
                throw new io.opentools.api.tool.OpenToolException(
                        "TEST_FLAKY", "First attempt fails.", "Retry the step.");
            }
            Path output = context.defaultOutputPath("flaky.txt");
            Files.writeString(output, "ok");
            return ToolResult.success("Flaky tool succeeded", "",
                    ResultTable.empty(), List.of(new OutputArtifact(output, "Result", "text/plain")));
        }
    }

    private static final class FilesEchoTool extends AbstractOpenTool {
        private static final ToolDescriptor DESCRIPTOR = new ToolDescriptor(
                "test.files",
                "Files Echo",
                "Count the files bound to a FILES parameter.",
                "Test",
                List.of(),
                List.of("Any"),
                List.of("text/plain"),
                "1.0.0",
                List.of(ToolParameter.requiredFiles("reads", "Reads", "Files to count."))
        );

        @Override
        public ToolDescriptor descriptor() {
            return DESCRIPTOR;
        }

        @Override
        public ToolResult execute(ToolRequest request, ToolExecutionContext context) throws Exception {
            List<Path> reads = request.paths("reads");
            Path output = context.defaultOutputPath("files.txt");
            Files.writeString(output, Integer.toString(reads.size()));
            return ToolResult.success("Counted files", "Counted " + reads.size() + " files.",
                    ResultTable.empty(), List.of(new OutputArtifact(output, "Count", "text/plain")));
        }
    }
}
