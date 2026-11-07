package io.opentools.core.workflow;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentools.api.tool.Cardinality;
import io.opentools.api.tool.InteractiveOpenTool;
import io.opentools.api.tool.OpenTool;
import io.opentools.api.tool.OutputPort;
import io.opentools.api.tool.ParameterType;
import io.opentools.api.tool.ToolDescriptor;
import io.opentools.api.tool.ToolRequest;
import io.opentools.api.tool.ValidationIssue;
import io.opentools.api.tool.ValidationResult;
import io.opentools.core.job.JobRecord;
import io.opentools.core.job.JobStatus;
import io.opentools.core.job.ToolExecutionService;
import io.opentools.core.tool.ToolRegistry;
import io.opentools.core.workspace.Project;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Compiles and executes dependency-ordered workflows with named artifact references.
 *
 * <p>Workflow parameters may contain structured references:</p>
 * <pre>
 * {"$output": "blast.bestHits"}
 * {"$output": "split.parts", "index": 0}
 * {"$output": "subset.index", "missing": "omit"}
 * {"$metric": "stats.records"}
 * {"$runId": "stats"}
 * </pre>
 *
 * <p>Every reference adds an implicit dependency, so {@code dependsOn} is only
 * needed for ordering that has no data reference.</p>
 */
public final class WorkflowRunner {
    private static final Object OMIT = new Object();
    private static final ObjectMapper JSON = new ObjectMapper();

    private final ToolRegistry registry;
    private final ToolExecutionService execution;
    private final Project project;
    private final WorkflowRunStore runStore;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);

    /**
     * Creates a workflow runner.
     *
     * @param registry tool registry
     * @param execution tool execution service
     * @param project project used for submitted jobs
     */
    public WorkflowRunner(ToolRegistry registry, ToolExecutionService execution, Project project) {
        this.registry = registry;
        this.execution = execution;
        this.project = project;
        this.runStore = new WorkflowRunStore(project);
    }

    /**
     * Normalizes resolved parameters before validation. CLI/MCP use this to
     * enforce workspace policy; the GUI uses it to resolve project-relative paths.
     */
    @FunctionalInterface
    public interface ParameterNormalizer {
        /**
         * Normalizes one step's parameters.
         *
         * @param descriptor target tool descriptor
         * @param parameters resolved parameters
         * @return normalized parameters
         * @throws Exception when normalization fails
         */
        Map<String, Object> normalize(ToolDescriptor descriptor, Map<String, Object> parameters)
                throws Exception;
    }

    /**
     * Receives step lifecycle callbacks for progress UIs.
     */
    public interface Listener {
        /** Called immediately before a step job is submitted. */
        default void stepStarted(String id) {
        }

        /** Called when a step reaches a terminal workflow status. */
        default void stepFinished(String id, String status) {
        }

        /** Called while a step's job reports progress. */
        default void stepProgress(String id, double fraction, String message) {
        }
    }

    /**
     * Requests cancellation of the running workflow. The active step job is
     * cancelled cooperatively and remaining steps are skipped.
     */
    public void cancel() {
        cancelled.set(true);
    }

    /**
     * Validates workflow structure, references, and cycles without starting a job.
     *
     * @param spec workflow definition
     * @param registry tool registry
     * @throws WorkflowException when the workflow is invalid
     */
    public static void validate(WorkflowSpec spec, ToolRegistry registry) {
        List<WorkflowProblem> problems = problems(spec, registry);
        if (!problems.isEmpty()) {
            WorkflowProblem first = problems.getFirst();
            throw new WorkflowException(first.code(), first.message(), first.suggestion());
        }
    }

    /**
     * Collects workflow validation problems without throwing.
     *
     * @param spec workflow definition
     * @param registry tool registry
     * @return problems in discovery order; empty when the workflow is valid
     */
    public static List<WorkflowProblem> problems(WorkflowSpec spec, ToolRegistry registry) {
        List<WorkflowProblem> problems = new ArrayList<>();
        if (spec == null) {
            problems.add(new WorkflowProblem("", "WORKFLOW_MISSING",
                    "Workflow definition is missing.", "Provide a workflow JSON object."));
            return problems;
        }
        if (spec.steps().size() > 100) {
            problems.add(new WorkflowProblem("", "WORKFLOW_TOO_LARGE",
                    "A workflow may contain at most 100 steps.", "Split the workflow into smaller files."));
            return problems;
        }
        Map<String, WorkflowStep> byId = new LinkedHashMap<>();
        for (WorkflowStep step : spec.steps()) {
            String stepId = step.id() == null ? "" : step.id();
            if (step.id() == null || step.id().isBlank()) {
                problems.add(new WorkflowProblem("", "WORKFLOW_STEP_ID_MISSING",
                        "Every workflow step needs a non-blank id.", "Add an id such as stats or plot."));
                continue;
            }
            if (!step.id().matches("[A-Za-z0-9_-]+")) {
                problems.add(new WorkflowProblem(stepId, "WORKFLOW_STEP_ID_INVALID",
                        "Step id contains unsupported characters: " + step.id(),
                        "Use letters, digits, underscore, or hyphen."));
            }
            if (byId.putIfAbsent(step.id(), step) != null) {
                problems.add(new WorkflowProblem(stepId, "WORKFLOW_STEP_ID_DUPLICATE",
                        "Duplicate workflow step id: " + step.id(), "Use unique ids for every step."));
            }
            if (step.toolId() == null || step.toolId().isBlank()) {
                problems.add(new WorkflowProblem(stepId, "WORKFLOW_TOOL_ID_MISSING",
                        "Step " + step.id() + " has no toolId.", "Add the tool id to run."));
            }
        }
        for (WorkflowStep step : spec.steps()) {
            if (step.id() == null || step.id().isBlank()) {
                continue;
            }
            OpenTool tool = step.toolId() == null || step.toolId().isBlank()
                    ? null
                    : registry.find(step.toolId()).orElse(null);
            boolean toolKnown = tool != null;
            if (!toolKnown) {
                problems.add(new WorkflowProblem(step.id(), "TOOL_NOT_FOUND",
                        "Unknown tool: " + step.toolId(),
                        "Call tools list to discover available tool IDs."));
            } else if (tool instanceof InteractiveOpenTool) {
                problems.add(new WorkflowProblem(step.id(), "TOOL_NOT_WORKFLOW_CAPABLE",
                        "Interactive tool cannot run as an automated workflow step: " + step.toolId(),
                        "Choose a non-interactive tool for workflow execution."));
            }
            for (String dependency : safeDependencies(step.id(), step.parameters(), step.dependsOn(), problems)) {
                if (!byId.containsKey(dependency)) {
                    problems.add(new WorkflowProblem(step.id(), "WORKFLOW_DEPENDENCY_MISSING",
                            "Step " + step.id() + " depends on unknown step " + dependency + ".",
                            "Check the dependsOn list and output references."));
                }
            }
            if (toolKnown) {
                try {
                    validateReferences(step, byId, registry);
                } catch (WorkflowException ex) {
                    problems.add(new WorkflowProblem(step.id(), ex.code(), ex.getMessage(), ex.suggestion()));
                }
            }
        }
        if (problems.isEmpty()) {
            try {
                topologicalOrder(spec, byId);
            } catch (WorkflowException ex) {
                if ("WORKFLOW_CYCLE".equals(ex.code())) {
                    problems.add(new WorkflowProblem("", ex.code(), ex.getMessage(), ex.suggestion()));
                }
            }
        }
        return problems;
    }

    private static Set<String> safeDependencies(
            String stepId,
            Map<String, Object> parameters,
            List<String> dependsOn,
            List<WorkflowProblem> problems
    ) {
        try {
            Set<String> dependencies = new LinkedHashSet<>(dependsOn);
            collectReferenceSteps(parameters, dependencies);
            return dependencies;
        } catch (WorkflowException ex) {
            problems.add(new WorkflowProblem(stepId, ex.code(), ex.getMessage(), ex.suggestion()));
            return Set.of();
        }
    }

    /**
     * Returns the execution order implied by explicit dependencies and output references.
     *
     * @param spec workflow definition
     * @return step ids in dependency order
     * @throws WorkflowException when a dependency is unknown or a cycle exists
     */
    public static List<String> order(WorkflowSpec spec) {
        return topologicalOrder(spec, byId(spec));
    }

    /**
     * Returns all transitive upstream steps of one step.
     *
     * @param spec workflow definition
     * @param stepId step to inspect
     * @return upstream step ids
     */
    public static Set<String> upstreamSteps(WorkflowSpec spec, String stepId) {
        Map<String, WorkflowStep> byId = byId(spec);
        if (!byId.containsKey(stepId)) {
            throw new WorkflowException("WORKFLOW_STEP_NOT_FOUND",
                    "Workflow has no step named " + stepId + ".", "Choose an existing step.");
        }
        Set<String> result = new LinkedHashSet<>();
        collectUpstream(stepId, byId, result);
        return result;
    }

    private static void collectUpstream(
            String stepId,
            Map<String, WorkflowStep> byId,
            Set<String> result
    ) {
        for (String dependency : dependencies(byId.get(stepId))) {
            if (byId.containsKey(dependency) && result.add(dependency)) {
                collectUpstream(dependency, byId, result);
            }
        }
    }

    private static Set<String> downstreamSteps(WorkflowSpec spec, String stepId) {
        Map<String, WorkflowStep> byId = byId(spec);
        Map<String, List<String>> children = new LinkedHashMap<>();
        for (WorkflowStep step : spec.steps()) {
            children.put(step.id(), new ArrayList<>());
        }
        for (WorkflowStep step : spec.steps()) {
            for (String dependency : dependencies(step)) {
                children.computeIfAbsent(dependency, ignored -> new ArrayList<>()).add(step.id());
            }
        }
        Set<String> result = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(stepId);
        while (!queue.isEmpty()) {
            String id = queue.removeFirst();
            if (!result.add(id)) {
                continue;
            }
            for (String child : children.getOrDefault(id, List.of())) {
                queue.addLast(child);
            }
        }
        return result;
    }

    /**
     * Runs a workflow.
     *
     * @param spec workflow definition
     * @param normalizer optional parameter normalizer
     * @param listener optional lifecycle listener
     * @return per-step status, run ids, outputs, and metrics
     * @throws Exception when a step cannot be prepared or executed
     */
    public Map<String, Object> run(
            WorkflowSpec spec,
            ParameterNormalizer normalizer,
            Listener listener
    ) throws Exception {
        return run(spec, normalizer, listener, Map.of(), null);
    }

    /**
     * Runs a workflow from one step, using already-completed outputs for its
     * upstream dependencies.
     *
     * @param spec workflow definition
     * @param normalizer optional parameter normalizer
     * @param listener optional lifecycle listener
     * @param seed outputs of upstream steps that must not run again
     * @param startStepId first step to run, or {@code null} for the whole workflow
     * @return per-step status, run ids, outputs, and metrics for the executed steps
     * @throws Exception when a step cannot be prepared or executed
     */
    public Map<String, Object> run(
            WorkflowSpec spec,
            ParameterNormalizer normalizer,
            Listener listener,
            Map<String, StepOutput> seed,
            String startStepId
    ) throws Exception {
        Instant startedAt = Instant.now();
        validate(spec, registry);
        Map<String, WorkflowStep> byId = byId(spec);
        Map<String, StepOutput> seeded = seed == null ? Map.of() : seed;
        if (startStepId != null && !byId.containsKey(startStepId)) {
            throw new WorkflowException("WORKFLOW_STEP_NOT_FOUND",
                    "Workflow has no step named " + startStepId + ".",
                    "Choose an existing step.");
        }
        Set<String> runSet = startStepId == null
                ? new LinkedHashSet<>(byId.keySet())
                : downstreamSteps(spec, startStepId);
        for (String id : runSet) {
            for (String dependency : dependencies(byId.get(id))) {
                if (!runSet.contains(dependency) && !seeded.containsKey(dependency)) {
                    throw new WorkflowException("WORKFLOW_SEED_MISSING",
                            "Running from " + startStepId + " needs outputs from upstream step " + dependency + ".",
                            "Run the upstream step first, or start from an earlier step.");
                }
            }
        }
        List<String> order = topologicalOrder(spec, byId);
        Map<String, StepOutput> completed = new ConcurrentHashMap<>(seeded);
        Map<String, String> statuses = new ConcurrentHashMap<>();
        for (String seededId : seeded.keySet()) {
            statuses.put(seededId, "SUCCEEDED");
        }
        Map<String, List<String>> children = children(spec);
        Map<String, AtomicInteger> remaining = new LinkedHashMap<>();
        ConcurrentLinkedQueue<String> ready = new ConcurrentLinkedQueue<>();
        for (String id : runSet) {
            int dependencyCount = 0;
            for (String dependency : dependencies(byId.get(id))) {
                if (runSet.contains(dependency)) {
                    dependencyCount++;
                }
            }
            remaining.put(id, new AtomicInteger(dependencyCount));
            if (dependencyCount == 0) {
                ready.add(id);
            }
        }

        Map<String, Map<String, Object>> entries = new ConcurrentHashMap<>();
        AtomicBoolean stopScheduling = new AtomicBoolean(false);
        AtomicInteger active = new AtomicInteger();
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            while (entries.size() < runSet.size()) {
                if (cancelled.get()) {
                    stopScheduling.set(true);
                }
                String id;
                while ((id = ready.poll()) != null) {
                    if (entries.containsKey(id)) {
                        continue;
                    }
                    String stepId = id;
                    active.incrementAndGet();
                    executor.submit(() -> {
                        try {
                            StepResult result = executeStep(
                                    stepId,
                                    byId.get(stepId),
                                    spec,
                                    completed,
                                    statuses,
                                    normalizer,
                                    listener,
                                    stopScheduling
                            );
                            finishStep(stepId, result, entries, statuses, children,
                                    remaining, ready, stopScheduling, listener);
                        } finally {
                            active.decrementAndGet();
                        }
                    });
                }
                if (entries.size() >= runSet.size()) {
                    break;
                }
                if (ready.isEmpty() && active.get() == 0) {
                    for (String id2 : runSet) {
                        if (entries.containsKey(id2)) {
                            continue;
                        }
                        Map<String, Object> entry = skippedEntry(
                                id2, byId.get(id2), "WORKFLOW_STOPPED");
                        finishStep(id2, new StepResult(entry, "SKIPPED", false),
                                entries, statuses, children, remaining, ready, stopScheduling, listener);
                    }
                    break;
                }
                Thread.sleep(20);
            }
        } finally {
            executor.shutdown();
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        }

        List<Map<String, Object>> stepResults = new ArrayList<>();
        for (String id : order) {
            if (runSet.contains(id)) {
                Map<String, Object> entry = entries.get(id);
                if (entry != null) {
                    stepResults.add(entry);
                }
            }
        }
        boolean stopped = stopScheduling.get() && !cancelled.get();

        long succeeded = runSet.stream()
                .filter(id -> "SUCCEEDED".equals(statuses.get(id)))
                .count();
        long failed = runSet.stream()
                .filter(id -> "FAILED".equals(statuses.get(id)))
                .count();
        long skipped = runSet.stream()
                .filter(id -> "SKIPPED".equals(statuses.get(id)))
                .count();
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("name", spec.name());
        response.put("continueOnError", spec.continueOnError());
        response.put("total", runSet.size());
        response.put("succeeded", succeeded);
        response.put("failed", failed);
        response.put("skipped", skipped);
        response.put("seeded", seeded.size());
        if (startStepId != null) {
            response.put("startedFrom", startStepId);
        }
        response.put("stoppedOnError", stopped);
        response.put("cancelled", cancelled.get());
        response.put("durationMs", Duration.between(startedAt, Instant.now()).toMillis());
        response.put("steps", stepResults);
        try {
            String workflowRunId = runStore.save(spec, response, startedAt);
            response.put("workflowRunId", workflowRunId);
        } catch (IOException ex) {
            response.put("runRecordError", ex.getMessage());
        }
        return response;
    }

    private record StepResult(
            Map<String, Object> entry,
            String status,
            boolean stop
    ) {
    }

    private StepResult executeStep(
            String id,
            WorkflowStep step,
            WorkflowSpec spec,
            Map<String, StepOutput> completed,
            Map<String, String> statuses,
            ParameterNormalizer normalizer,
            Listener listener,
            AtomicBoolean stopScheduling
    ) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("id", id);
        entry.put("toolId", step.toolId());
        if (cancelled.get()) {
            return new StepResult(skippedEntry(id, step, "WORKFLOW_CANCELLED"), "SKIPPED", false);
        }
        if (stopScheduling.get()) {
            return new StepResult(skippedEntry(id, step, "WORKFLOW_STOPPED"), "SKIPPED", false);
        }
        boolean dependencyFailed = dependencies(step).stream()
                .anyMatch(dependency -> !"SUCCEEDED".equals(statuses.get(dependency)));
        if (dependencyFailed) {
            return new StepResult(
                    skippedEntry(id, step, "WORKFLOW_DEPENDENCY_FAILED"), "SKIPPED", false);
        }
        try {
            if (!conditionMatches(step, completed)) {
                entry.put("status", "SKIPPED");
                entry.put("errorCode", "WORKFLOW_CONDITION_FALSE");
                entry.put("condition", false);
                entry.put("issues", List.of());
                return new StepResult(entry, "SKIPPED", false);
            }
            ToolDescriptor descriptor = toolDescriptor(step.toolId());
            Map<String, Object> parameters = resolveParameters(step, completed, descriptor);
            if (normalizer != null) {
                parameters = normalizer.normalize(descriptor, parameters);
            }
            ToolRequest request = new ToolRequest(step.toolId(), parameters);
            ValidationResult validation = execution.validate(request);
            if (!validation.valid()) {
                ValidationIssue first = validation.issues().stream()
                        .filter(issue -> issue.severity() == ValidationIssue.Severity.ERROR)
                        .findFirst()
                        .orElse(null);
                throw new WorkflowException(
                        "VALIDATION_FAILED",
                        first == null ? "Input validation failed." : first.message(),
                        first == null ? "Correct the step parameters." : first.suggestion()
                );
            }
            if (listener != null) {
                listener.stepStarted(id);
            }
            int attempts = 1 + step.retry();
            String runId = null;
            JobRecord job = null;
            StepOutput output = null;
            for (int attempt = 1; attempt <= attempts; attempt++) {
                try {
                    if (attempt > 1 && listener != null) {
                        listener.stepProgress(id, 0,
                                "Retry " + (attempt - 1) + "/" + step.retry());
                    }
                    runId = execution.submit(project, request);
                    job = await(runId, id, listener, timeoutSeconds(step));
                    if (job.status() != JobStatus.SUCCEEDED) {
                        throw new WorkflowException(
                                job.errorCode() == null ? "WORKFLOW_STEP_FAILED" : job.errorCode(),
                                job.errorMessage() == null
                                        ? "Workflow step " + id + " ended with " + job.status() + "."
                                        : job.errorMessage(),
                                "Inspect the step run directory and log."
                        );
                    }
                    output = readStepOutput(runId, descriptor);
                    break;
                } catch (WorkflowException ex) {
                    if ("WORKFLOW_CANCELLED".equals(ex.code()) || attempt >= attempts) {
                        throw ex;
                    }
                } catch (Exception ex) {
                    if (attempt >= attempts) {
                        throw ex;
                    }
                }
            }
            if (output == null || job == null) {
                throw new WorkflowException("WORKFLOW_STEP_FAILED",
                        "Workflow step " + id + " produced no result.",
                        "Inspect the step run directory and log.");
            }
            entry.put("runId", runId);
            entry.put("attempts", attempts);
            entry.put("status", job.status().name());
            completed.put(id, output);
            entry.put("outputs", outputsToMap(output.outputs()));
            entry.put("metrics", output.metrics());
            entry.put("issues", List.of());
            return new StepResult(entry, "SUCCEEDED", false);
        } catch (WorkflowException ex) {
            entry.put("status", "FAILED");
            entry.put("errorCode", ex.code());
            entry.put("errorMessage", ex.getMessage());
            entry.put("issues", List.of());
            return new StepResult(entry, "FAILED",
                    !continueAfterFailure(step, spec) || "WORKFLOW_CANCELLED".equals(ex.code()));
        } catch (Exception ex) {
            entry.put("status", "FAILED");
            entry.put("errorCode", "WORKFLOW_STEP_FAILED");
            entry.put("errorMessage", rootMessage(ex));
            entry.put("issues", List.of());
            return new StepResult(entry, "FAILED", !continueAfterFailure(step, spec));
        }
    }

    private void finishStep(
            String id,
            StepResult result,
            Map<String, Map<String, Object>> entries,
            Map<String, String> statuses,
            Map<String, List<String>> children,
            Map<String, AtomicInteger> remaining,
            ConcurrentLinkedQueue<String> ready,
            AtomicBoolean stopScheduling,
            Listener listener
    ) {
        if (entries.putIfAbsent(id, result.entry()) != null) {
            return;
        }
        statuses.put(id, result.status());
        if (result.stop()) {
            stopScheduling.set(true);
        }
        if (listener != null) {
            listener.stepFinished(id, result.status());
        }
        for (String child : children.getOrDefault(id, List.of())) {
            AtomicInteger left = remaining.get(child);
            if (left != null && left.decrementAndGet() == 0) {
                ready.add(child);
            }
        }
    }

    private static Map<String, Object> skippedEntry(
            String id,
            WorkflowStep step,
            String errorCode
    ) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("id", id);
        entry.put("toolId", step.toolId());
        entry.put("status", "SKIPPED");
        entry.put("errorCode", errorCode);
        entry.put("issues", List.of());
        return entry;
    }

    private static Map<String, List<String>> children(WorkflowSpec spec) {
        Map<String, List<String>> children = new LinkedHashMap<>();
        for (WorkflowStep step : spec.steps()) {
            children.put(step.id(), new ArrayList<>());
        }
        for (WorkflowStep step : spec.steps()) {
            for (String dependency : dependencies(step)) {
                children.computeIfAbsent(dependency, ignored -> new ArrayList<>()).add(step.id());
            }
        }
        return children;
    }

    private static int timeoutSeconds(WorkflowStep step) {
        return step.timeoutSeconds() == null ? 3600 : step.timeoutSeconds();
    }

    private static boolean continueAfterFailure(WorkflowStep step, WorkflowSpec spec) {
        return step.continueOnError() == null ? spec.continueOnError() : step.continueOnError();
    }

    private JobRecord await(String runId, String stepId, Listener listener, int timeoutSeconds)
            throws Exception {
        JobRecord job = execution.find(runId);
        long deadline = System.nanoTime() + timeoutSeconds * 1_000_000_000L;
        while ((job.status() == JobStatus.QUEUED || job.status() == JobStatus.RUNNING)
                && System.nanoTime() < deadline) {
            if (cancelled.get()) {
                execution.cancel(runId);
                throw new WorkflowException("WORKFLOW_CANCELLED",
                        "Workflow was cancelled while step " + stepId + " was running.",
                        "Adjust the workflow and run it again.");
            }
            if (listener != null) {
                listener.stepProgress(stepId, job.progress(), job.progressMessage());
            }
            Thread.sleep(200);
            job = execution.find(runId);
        }
        if (job.status() == JobStatus.QUEUED || job.status() == JobStatus.RUNNING) {
            if (cancelled.get()) {
                execution.cancel(runId);
                throw new WorkflowException("WORKFLOW_CANCELLED",
                        "Workflow was cancelled while step " + stepId + " was running.",
                        "Adjust the workflow and run it again.");
            }
            throw new WorkflowException("WORKFLOW_TIMEOUT",
                    "Workflow step exceeded its " + timeoutSeconds
                            + "-second automation timeout: " + runId,
                    "Inspect the running job, increase timeoutSeconds, or split the workload.");
        }
        return job;
    }

    /**
     * Reads one succeeded run's keyed outputs and metrics.
     *
     * @param runId run identifier
     * @param descriptor tool descriptor that declares the output ports
     * @return resolved step output
     * @throws Exception when the result cannot be read
     */
    public StepOutput readStepOutput(String runId, ToolDescriptor descriptor) throws Exception {
        JobRecord job = execution.find(runId);
        Path resultPath = job.runDirectory().resolve("result.json");
        if (!Files.isRegularFile(resultPath)) {
            throw new WorkflowException("WORKFLOW_RESULT_MISSING",
                    "Successful workflow step has no result.json: " + runId,
                    "Inspect the run directory.");
        }
        JsonNode root = JSON.readTree(resultPath.toFile());
        Map<String, OutputPort> declared = new LinkedHashMap<>();
        for (OutputPort port : descriptor.outputs()) {
            declared.put(port.id(), port);
        }

        Map<String, OutputValue> outputs = new LinkedHashMap<>();
        JsonNode outputsNode = root.path("outputs");
        if (outputsNode.isObject() && !outputsNode.isEmpty()) {
            outputsNode.fields().forEachRemaining(entry -> {
                String port = entry.getKey();
                JsonNode value = entry.getValue();
                String title = value.path("title").asText(port);
                String mediaType = value.path("mediaType").asText("application/octet-stream");
                Cardinality cardinality = cardinality(
                        value.path("cardinality").asText("OPTIONAL_MULTIPLE"));
                boolean primary = value.path("primary").asBoolean(false);
                List<OutputArtifactRef> artifacts = new ArrayList<>();
                for (JsonNode artifact : value.path("artifacts")) {
                    String path = artifact.path("path").asText("");
                    if (path.isBlank()) {
                        continue;
                    }
                    artifacts.add(new OutputArtifactRef(
                            artifact.path("port").asText(port),
                            artifact.path("title").asText(title),
                            path,
                            artifact.path("mediaType").asText(mediaType)
                    ));
                }
                outputs.put(port, new OutputValue(port, title, mediaType, cardinality, primary, artifacts));
            });
        } else {
            Map<String, List<OutputArtifactRef>> grouped = new LinkedHashMap<>();
            for (JsonNode artifact : root.path("artifacts")) {
                String path = artifact.path("path").asText("");
                if (path.isBlank()) {
                    continue;
                }
                String port = artifact.path("port").asText("out");
                grouped.computeIfAbsent(port, ignored -> new ArrayList<>()).add(new OutputArtifactRef(
                        port,
                        artifact.path("title").asText(port),
                        path,
                        artifact.path("mediaType").asText("application/octet-stream")
                ));
            }
            for (Map.Entry<String, List<OutputArtifactRef>> entry : grouped.entrySet()) {
                String port = entry.getKey();
                List<OutputArtifactRef> artifacts = entry.getValue();
                OutputPort declaration = declared.get(port);
                String title = declaration == null ? artifacts.getFirst().title() : declaration.title();
                String mediaType = declaration == null ? artifacts.getFirst().mediaType() : declaration.mediaType();
                Cardinality cardinality = declaration == null
                        ? (artifacts.size() > 1 ? Cardinality.MULTIPLE : Cardinality.SINGLE)
                        : declaration.cardinality();
                boolean primary = declaration != null && declaration.primary();
                outputs.put(port, new OutputValue(port, title, mediaType, cardinality, primary, artifacts));
            }
        }

        Map<String, Object> metrics = JSON.convertValue(
                root.path("metrics"),
                new TypeReference<LinkedHashMap<String, Object>>() {
                }
        );
        return new StepOutput(runId, outputs, metrics);
    }

    private Map<String, Object> resolveParameters(
            WorkflowStep step,
            Map<String, StepOutput> completed,
            ToolDescriptor descriptor
    ) {
        Map<String, ParameterType> types = new LinkedHashMap<>();
        for (var parameter : descriptor.parameters()) {
            types.put(parameter.id(), parameter.type());
        }
        Map<String, Object> resolved = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : step.parameters().entrySet()) {
            Object value = resolveValue(entry.getValue(), completed, types.get(entry.getKey()));
            if (value != OMIT) {
                resolved.put(entry.getKey(), value);
            }
        }
        return resolved;
    }

    private Object resolveValue(
            Object value,
            Map<String, StepOutput> completed,
            ParameterType targetType
    ) {
        if (value instanceof Map<?, ?> map) {
            if (map.containsKey("$output")) {
                return resolveOutput(map, completed, targetType);
            }
            if (map.containsKey("$metric")) {
                return resolveMetric(map, completed);
            }
            if (map.containsKey("$runId")) {
                return resolveRunId(map, completed);
            }
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                copy.put(String.valueOf(entry.getKey()), resolveValue(entry.getValue(), completed, null));
            }
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>();
            for (Object item : list) {
                copy.add(resolveValue(item, completed, null));
            }
            return copy;
        }
        return value;
    }

    private Object resolveOutput(
            Map<?, ?> reference,
            Map<String, StepOutput> completed,
            ParameterType targetType
    ) {
        String[] key = splitReference(String.valueOf(reference.get("$output")), "$output");
        StepOutput step = completed.get(key[0]);
        if (step == null) {
            throw new WorkflowException("WORKFLOW_DEPENDENCY_NOT_READY",
                    "Output reference points at a step that has not succeeded: " + key[0],
                    "Check dependsOn and earlier failures.");
        }
        OutputValue output = step.outputs().get(key[1]);
        if (output == null || output.artifacts().isEmpty()) {
            if ("omit".equals(reference.get("missing"))) {
                return targetType == ParameterType.FILES ? List.of() : OMIT;
            }
            throw new WorkflowException("OUTPUT_PORT_NOT_PRODUCED",
                    "Step " + key[0] + " did not produce output port " + key[1] + ".",
                    "Check the step result or remove the optional reference.");
        }
        Integer index = integer(reference.get("index"));
        List<String> paths = output.paths();
        if (index != null) {
            if (index < 0 || index >= paths.size()) {
                throw new WorkflowException("OUTPUT_INDEX_OUT_OF_RANGE",
                        "Step " + key[0] + " output " + key[1] + " has no artifact at index " + index + ".",
                        "Check the output artifacts or use a valid index.");
            }
            String path = paths.get(index);
            return targetType == ParameterType.FILES ? List.of(path) : path;
        }
        if (targetType == ParameterType.FILES) {
            return paths;
        }
        if (paths.size() != 1) {
            throw new WorkflowException("OUTPUT_INDEX_REQUIRED",
                    "Step " + key[0] + " output " + key[1] + " has " + paths.size() + " artifacts.",
                    "Add an index or bind the port to a FILES parameter.");
        }
        return paths.getFirst();
    }

    private boolean conditionMatches(WorkflowStep step, Map<String, StepOutput> completed) {
        Map<String, Object> condition = step.when();
        if (condition == null || condition.isEmpty()) {
            return true;
        }
        if (condition.containsKey("$metric")) {
            String[] key = splitReference(String.valueOf(condition.get("$metric")), "$metric");
            StepOutput output = completed.get(key[0]);
            Object value = output == null ? null : output.metrics().get(key[1]);
            return compareCondition(value, condition);
        }
        if (condition.containsKey("$output")) {
            String[] key = splitReference(String.valueOf(condition.get("$output")), "$output");
            StepOutput output = completed.get(key[0]);
            OutputValue value = output == null ? null : output.outputs().get(key[1]);
            boolean exists = value != null && !value.artifacts().isEmpty();
            return condition.containsKey("exists") ? exists == truthy(condition.get("exists")) : exists;
        }
        if (condition.containsKey("$runId")) {
            String stepId = String.valueOf(condition.get("$runId"));
            boolean exists = completed.containsKey(stepId);
            return condition.containsKey("exists") ? exists == truthy(condition.get("exists")) : exists;
        }
        throw new WorkflowException("WORKFLOW_CONDITION_INVALID",
                "Condition must use $metric, $output, or $runId.",
                "Use a lightweight condition such as {\"$metric\":\"stats.sequences\",\"gt\":0}.");
    }

    private boolean compareCondition(Object value, Map<String, Object> condition) {
        String operator = null;
        for (String candidate : List.of("eq", "ne", "gt", "gte", "lt", "lte")) {
            if (condition.containsKey(candidate)) {
                operator = candidate;
                break;
            }
        }
        if (operator == null) {
            if (condition.containsKey("exists")) {
                return (value != null) == truthy(condition.get("exists"));
            }
            return value != null;
        }
        Object expected = condition.get(operator);
        return switch (operator) {
            case "eq" -> valueEquals(value, expected);
            case "ne" -> !valueEquals(value, expected);
            case "gt" -> compareNumbers(value, expected) > 0;
            case "gte" -> compareNumbers(value, expected) >= 0;
            case "lt" -> compareNumbers(value, expected) < 0;
            case "lte" -> compareNumbers(value, expected) <= 0;
            default -> false;
        };
    }

    private static boolean valueEquals(Object value, Object expected) {
        if (value == null) {
            return expected == null;
        }
        if (value instanceof Number || expected instanceof Number) {
            try {
                return Double.parseDouble(String.valueOf(value))
                        == Double.parseDouble(String.valueOf(expected));
            } catch (NumberFormatException ignored) {
                // Fall through to string comparison.
            }
        }
        return String.valueOf(value).equals(String.valueOf(expected));
    }

    private static int compareNumbers(Object value, Object expected) {
        try {
            return Double.compare(
                    Double.parseDouble(String.valueOf(value)),
                    Double.parseDouble(String.valueOf(expected))
            );
        } catch (NumberFormatException ex) {
            throw new WorkflowException("WORKFLOW_CONDITION_INVALID",
                    "Numeric comparison requires numeric values: " + value + " / " + expected,
                    "Use eq/ne for text or provide numeric metrics.");
        }
    }

    private static boolean truthy(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    private Object resolveMetric(Map<?, ?> reference, Map<String, StepOutput> completed) {
        String[] key = splitReference(String.valueOf(reference.get("$metric")), "$metric");
        StepOutput step = completed.get(key[0]);
        if (step == null) {
            throw new WorkflowException("WORKFLOW_DEPENDENCY_NOT_READY",
                    "Metric reference points at a step that has not succeeded: " + key[0],
                    "Check dependsOn and earlier failures.");
        }
        if (!step.metrics().containsKey(key[1])) {
            throw new WorkflowException("WORKFLOW_METRIC_MISSING",
                    "Step " + key[0] + " has no metric " + key[1] + ".",
                    "Check the step result metrics.");
        }
        return step.metrics().get(key[1]);
    }

    private Object resolveRunId(Map<?, ?> reference, Map<String, StepOutput> completed) {
        String stepId = String.valueOf(reference.get("$runId"));
        StepOutput step = completed.get(stepId);
        if (step == null) {
            throw new WorkflowException("WORKFLOW_DEPENDENCY_NOT_READY",
                    "RunId reference points at a step that has not succeeded: " + stepId,
                    "Check dependsOn and earlier failures.");
        }
        return step.runId();
    }

    private static void validateReferences(
            WorkflowStep step,
            Map<String, WorkflowStep> byId,
            ToolRegistry registry
    ) {
        validateCondition(step, byId, registry);
        Map<String, ParameterType> types = new LinkedHashMap<>();
        for (var parameter : toolDescriptor(step.toolId(), registry).parameters()) {
            types.put(parameter.id(), parameter.type());
        }
        for (Map.Entry<String, Object> entry : step.parameters().entrySet()) {
            validateValue(entry.getValue(), types.get(entry.getKey()), byId, registry, step.id());
        }
    }

    private static void validateCondition(
            WorkflowStep step,
            Map<String, WorkflowStep> byId,
            ToolRegistry registry
    ) {
        Map<String, Object> when = step.when();
        if (when == null || when.isEmpty()) {
            return;
        }
        int sources = (when.containsKey("$metric") ? 1 : 0)
                + (when.containsKey("$output") ? 1 : 0)
                + (when.containsKey("$runId") ? 1 : 0);
        if (sources != 1) {
            throw new WorkflowException("WORKFLOW_CONDITION_INVALID",
                    "Step " + step.id() + " condition must use exactly one of $metric, $output, or $runId.",
                    "Use a lightweight condition such as {\"$metric\":\"stats.sequences\",\"gt\":0}.");
        }
        int operators = 0;
        for (String operator : List.of("eq", "ne", "gt", "gte", "lt", "lte", "exists")) {
            if (when.containsKey(operator)) {
                operators++;
            }
        }
        if (operators > 1) {
            throw new WorkflowException("WORKFLOW_CONDITION_INVALID",
                    "Step " + step.id() + " condition has more than one operator.",
                    "Use exactly one of eq, ne, gt, gte, lt, lte, or exists.");
        }
        if (when.containsKey("$metric")) {
            String[] key = splitReference(String.valueOf(when.get("$metric")), "$metric");
            if (!byId.containsKey(key[0])) {
                throw new WorkflowException("WORKFLOW_CONDITION_INVALID",
                        "Step " + step.id() + " condition references unknown step " + key[0] + ".",
                        "Check the step id.");
            }
        } else if (when.containsKey("$output")) {
            String[] key = splitReference(String.valueOf(when.get("$output")), "$output");
            WorkflowStep upstream = byId.get(key[0]);
            if (upstream == null) {
                throw new WorkflowException("WORKFLOW_CONDITION_INVALID",
                        "Step " + step.id() + " condition references unknown step " + key[0] + ".",
                        "Check the step id.");
            }
            boolean known = toolDescriptor(upstream.toolId(), registry).outputs().stream()
                    .anyMatch(port -> port.id().equals(key[1]));
            if (!known) {
                throw new WorkflowException("WORKFLOW_CONDITION_INVALID",
                        "Step " + step.id() + " condition references unknown output " + key[0] + "." + key[1] + ".",
                        "Check the output port.");
            }
        } else if (!byId.containsKey(String.valueOf(when.get("$runId")))) {
            throw new WorkflowException("WORKFLOW_CONDITION_INVALID",
                    "Step " + step.id() + " condition references unknown step "
                            + when.get("$runId") + ".",
                    "Check the step id.");
        }
    }

    private static void validateValue(
            Object value,
            ParameterType targetType,
            Map<String, WorkflowStep> byId,
            ToolRegistry registry,
            String owner
    ) {
        if (value instanceof Map<?, ?> map) {
            int sentinels = (map.containsKey("$output") ? 1 : 0)
                    + (map.containsKey("$metric") ? 1 : 0)
                    + (map.containsKey("$runId") ? 1 : 0);
            if (sentinels > 1) {
                throw new WorkflowException("WORKFLOW_REFERENCE_INVALID",
                        "Step " + owner + " has a reference with multiple source keys.",
                        "Use exactly one of $output, $metric, or $runId.");
            }
            if (map.containsKey("$output")) {
                validateOutputReference(map, targetType, byId, registry, owner);
                return;
            }
            if (map.containsKey("$metric")) {
                String[] key = splitReference(String.valueOf(map.get("$metric")), "$metric");
                if (!byId.containsKey(key[0])) {
                    throw new WorkflowException("WORKFLOW_REFERENCE_UNKNOWN_STEP",
                            "Step " + owner + " references unknown metric step " + key[0] + ".",
                            "Check the step id.");
                }
                if (targetType == ParameterType.FILES) {
                    throw new WorkflowException("OUTPUT_TYPE_MISMATCH",
                            "Step " + owner + " binds a metric to a FILES parameter.",
                            "Use an output reference for file lists.");
                }
                return;
            }
            if (map.containsKey("$runId")) {
                String stepId = String.valueOf(map.get("$runId"));
                if (!byId.containsKey(stepId)) {
                    throw new WorkflowException("WORKFLOW_REFERENCE_UNKNOWN_STEP",
                            "Step " + owner + " references unknown run step " + stepId + ".",
                            "Check the step id.");
                }
                if (targetType == ParameterType.FILES) {
                    throw new WorkflowException("OUTPUT_TYPE_MISMATCH",
                            "Step " + owner + " binds a run id to a FILES parameter.",
                            "Use an output reference for file lists.");
                }
                return;
            }
            for (Object nested : map.values()) {
                validateValue(nested, null, byId, registry, owner);
            }
            return;
        }
        if (value instanceof List<?> list) {
            for (Object nested : list) {
                validateValue(nested, null, byId, registry, owner);
            }
        }
    }

    private static void validateOutputReference(
            Map<?, ?> map,
            ParameterType targetType,
            Map<String, WorkflowStep> byId,
            ToolRegistry registry,
            String owner
    ) {
        String[] key = splitReference(String.valueOf(map.get("$output")), "$output");
        WorkflowStep upstream = byId.get(key[0]);
        if (upstream == null) {
            throw new WorkflowException("WORKFLOW_REFERENCE_UNKNOWN_STEP",
                    "Step " + owner + " references unknown output step " + key[0] + ".",
                    "Check the step id.");
        }
        ToolDescriptor descriptor = toolDescriptor(upstream.toolId(), registry);
        OutputPort port = descriptor.outputs().stream()
                .filter(candidate -> candidate.id().equals(key[1]))
                .findFirst()
                .orElse(null);
        if (port == null) {
            throw new WorkflowException("OUTPUT_PORT_UNKNOWN",
                    "Step " + owner + " references undeclared output " + key[0] + "." + key[1] + ".",
                    "Use one of: " + descriptor.outputs().stream().map(OutputPort::id).toList());
        }
        Object missing = map.get("missing");
        if (missing != null && !"error".equals(missing) && !"omit".equals(missing)) {
            throw new WorkflowException("WORKFLOW_REFERENCE_INVALID",
                    "Step " + owner + " has an invalid missing policy: " + missing,
                    "Use \"error\" or \"omit\".");
        }
        Integer index = integer(map.get("index"));
        if (index != null) {
            if (index < 0) {
                throw new WorkflowException("OUTPUT_INDEX_OUT_OF_RANGE",
                        "Step " + owner + " has a negative output index.",
                        "Use a zero-based non-negative index.");
            }
            if (!port.cardinality().allowsMultiple() && index != 0) {
                throw new WorkflowException("OUTPUT_INDEX_OUT_OF_RANGE",
                        "Step " + owner + " indexes output " + key[0] + "." + key[1]
                                + " which can only have one artifact.",
                        "Remove the index or use the only artifact.");
            }
            return;
        }
        if (port.cardinality().allowsMultiple() && targetType != ParameterType.FILES) {
            throw new WorkflowException("OUTPUT_INDEX_REQUIRED",
                    "Step " + owner + " binds a multi-file output " + key[0] + "." + key[1]
                            + " without an index.",
                    "Add an index or bind it to a FILES parameter.");
        }
    }

    private static List<String> topologicalOrder(
            WorkflowSpec spec,
            Map<String, WorkflowStep> byId
    ) {
        Map<String, Set<String>> dependencies = new LinkedHashMap<>();
        Map<String, List<String>> children = new LinkedHashMap<>();
        for (WorkflowStep step : spec.steps()) {
            dependencies.put(step.id(), dependencies(step));
            children.put(step.id(), new ArrayList<>());
        }
        for (WorkflowStep step : spec.steps()) {
            for (String dependency : dependencies.get(step.id())) {
                if (!byId.containsKey(dependency)) {
                    throw new WorkflowException("WORKFLOW_DEPENDENCY_MISSING",
                            "Step " + step.id() + " depends on unknown step " + dependency + ".",
                            "Check the dependsOn list and output references.");
                }
                if (dependency.equals(step.id())) {
                    throw new WorkflowException("WORKFLOW_CYCLE",
                            "Step " + step.id() + " depends on itself.",
                            "Remove the self-dependency.");
                }
                children.get(dependency).add(step.id());
            }
        }
        Map<String, Integer> indegree = new LinkedHashMap<>();
        for (WorkflowStep step : spec.steps()) {
            indegree.put(step.id(), dependencies.get(step.id()).size());
        }
        Deque<String> ready = new ArrayDeque<>();
        for (WorkflowStep step : spec.steps()) {
            if (indegree.get(step.id()) == 0) {
                ready.addLast(step.id());
            }
        }
        List<String> order = new ArrayList<>();
        while (!ready.isEmpty()) {
            String id = ready.removeFirst();
            order.add(id);
            for (String child : children.get(id)) {
                int remaining = indegree.merge(child, -1, Integer::sum);
                if (remaining == 0) {
                    ready.addLast(child);
                }
            }
        }
        if (order.size() != byId.size()) {
            throw new WorkflowException("WORKFLOW_CYCLE",
                    "The workflow contains a dependency cycle.",
                    "Remove cyclic dependsOn edges or output references.");
        }
        return order;
    }

    private static Map<String, WorkflowStep> byId(WorkflowSpec spec) {
        Map<String, WorkflowStep> byId = new LinkedHashMap<>();
        for (WorkflowStep step : spec.steps()) {
            byId.put(step.id(), step);
        }
        return byId;
    }

    private static Set<String> dependencies(WorkflowStep step) {
        Set<String> dependencies = new LinkedHashSet<>(step.dependsOn());
        collectReferenceSteps(step.parameters(), dependencies);
        Map<String, Object> when = step.when();
        if (when != null) {
            if (when.containsKey("$output")) {
                dependencies.add(splitReference(
                        String.valueOf(when.get("$output")), "$output")[0]);
            } else if (when.containsKey("$metric")) {
                dependencies.add(splitReference(
                        String.valueOf(when.get("$metric")), "$metric")[0]);
            } else if (when.containsKey("$runId")) {
                dependencies.add(String.valueOf(when.get("$runId")));
            }
        }
        return dependencies;
    }

    private static void collectReferenceSteps(Object value, Set<String> dependencies) {
        if (value instanceof Map<?, ?> map) {
            if (map.containsKey("$output")) {
                String[] key = splitReference(String.valueOf(map.get("$output")), "$output");
                dependencies.add(key[0]);
                return;
            }
            if (map.containsKey("$metric")) {
                String[] key = splitReference(String.valueOf(map.get("$metric")), "$metric");
                dependencies.add(key[0]);
                return;
            }
            if (map.containsKey("$runId")) {
                dependencies.add(String.valueOf(map.get("$runId")));
                return;
            }
            for (Object nested : map.values()) {
                collectReferenceSteps(nested, dependencies);
            }
            return;
        }
        if (value instanceof List<?> list) {
            for (Object nested : list) {
                collectReferenceSteps(nested, dependencies);
            }
        }
    }

    private static String[] splitReference(String value, String field) {
        int dot = value == null ? -1 : value.indexOf('.');
        if (dot <= 0 || dot == value.length() - 1) {
            throw new WorkflowException("WORKFLOW_REFERENCE_INVALID",
                    "Invalid " + field + " reference: " + value,
                    "Use step.port, step.metric, or a step id.");
        }
        return new String[]{value.substring(0, dot), value.substring(dot + 1)};
    }

    private static Integer integer(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        throw new WorkflowException("WORKFLOW_REFERENCE_INVALID",
                "Output index must be a number: " + value,
                "Use a zero-based integer index.");
    }

    private static Cardinality cardinality(String value) {
        try {
            return Cardinality.valueOf(value);
        } catch (IllegalArgumentException ex) {
            return Cardinality.OPTIONAL_MULTIPLE;
        }
    }

    private ToolDescriptor toolDescriptor(String toolId) {
        return toolDescriptor(toolId, registry);
    }

    private static ToolDescriptor toolDescriptor(String toolId, ToolRegistry registry) {
        OpenTool tool = registry.find(toolId)
                .orElseThrow(() -> new WorkflowException(
                        "TOOL_NOT_FOUND",
                        "Unknown tool: " + toolId,
                        "Call tools list to discover available tool IDs."
                ));
        return tool.descriptor();
    }

    private static Map<String, Object> outputsToMap(Map<String, OutputValue> outputs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, OutputValue> entry : outputs.entrySet()) {
            result.put(entry.getKey(), entry.getValue().toMap());
        }
        return result;
    }

    private static String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }
}
