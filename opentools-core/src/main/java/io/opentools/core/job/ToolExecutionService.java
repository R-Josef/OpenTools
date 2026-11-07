package io.opentools.core.job;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.opentools.api.tool.CancellationToken;
import io.opentools.api.tool.Cardinality;
import io.opentools.api.tool.InteractiveOpenTool;
import io.opentools.api.tool.OpenTool;
import io.opentools.api.tool.OpenToolException;
import io.opentools.api.tool.OutputArtifact;
import io.opentools.api.tool.OutputPort;
import io.opentools.api.tool.ParameterType;
import io.opentools.api.tool.ToolDescriptor;
import io.opentools.api.tool.ToolExecutionContext;
import io.opentools.api.tool.ToolParameter;
import io.opentools.api.tool.ToolRequest;
import io.opentools.api.tool.ToolResult;
import io.opentools.api.tool.ValidationResult;
import io.opentools.core.tool.ToolRegistry;
import io.opentools.core.util.Hashing;
import io.opentools.core.util.Log;
import io.opentools.core.workspace.Project;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Validates, queues, and runs tools, persisting status, progress, and results.
 */
public final class ToolExecutionService implements AutoCloseable {
    private static final long PROGRESS_THROTTLE_NANOS = 200_000_000L;

    private final ToolRegistry registry;
    private final JobStore jobStore;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "opentools-job-heartbeat");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<String, CancellationToken> cancellations = new ConcurrentHashMap<>();
    private final Map<String, Future<?>> futures = new ConcurrentHashMap<>();
    private final Map<String, ProgressState> progressStates = new ConcurrentHashMap<>();
    private final Set<String> activeRuns = ConcurrentHashMap.newKeySet();
    private final Set<String> startedRuns = ConcurrentHashMap.newKeySet();
    private final Semaphore concurrency;
    private final int maxConcurrent;
    private final ObjectMapper objectMapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private volatile boolean closing;

    public ToolExecutionService(ToolRegistry registry, JobStore jobStore) {
        this.registry = registry;
        this.jobStore = jobStore;
        this.maxConcurrent = configuredConcurrency();
        this.concurrency = new Semaphore(maxConcurrent, true);
        this.heartbeatExecutor.scheduleAtFixedRate(this::refreshHeartbeats, 15, 15, TimeUnit.SECONDS);
        this.heartbeatExecutor.scheduleAtFixedRate(this::pollCancellationRequests, 2, 2, TimeUnit.SECONDS);
    }

    /**
     * Returns the maximum number of concurrently running jobs.
     *
     * @return configured concurrency limit
     */
    public int maxConcurrent() {
        return maxConcurrent;
    }

    public ValidationResult validate(ToolRequest request) {
        OpenTool tool = registry.find(request.toolId())
                .orElseThrow(() -> new OpenToolException("TOOL_NOT_FOUND", "Unknown tool: " + request.toolId(), "Run `tools list`."));
        return tool.validate(withDefaults(tool, request));
    }

    public String submit(Project project, ToolRequest request) throws SQLException, IOException {
        OpenTool tool = registry.find(request.toolId())
                .orElseThrow(() -> new OpenToolException("TOOL_NOT_FOUND", "Unknown tool: " + request.toolId(), "Run `tools list`."));
        ToolRequest effectiveRequest = withDefaults(tool, request);
        ValidationResult validationResult = tool.validate(effectiveRequest);
        if (!validationResult.valid()) {
            throw new ToolValidationException(validationResult);
        }

        String runId = UUID.randomUUID().toString();
        Path runDirectory = project.runsDirectory().resolve(runId);
        Files.createDirectories(runDirectory.resolve("outputs"));
        Files.createDirectories(runDirectory.resolve("tmp"));

        String paramsJson = objectMapper.writeValueAsString(effectiveRequest.parameters());
        Files.writeString(runDirectory.resolve("params.json"), paramsJson + System.lineSeparator());

        JobRecord queued = new JobRecord(
                runId,
                effectiveRequest.toolId(),
                tool.descriptor().version(),
                JobStatus.QUEUED,
                Instant.now(),
                null,
                null,
                0.0,
                "Queued",
                paramsJson,
                null,
                null,
                null,
                runDirectory
        );
        jobStore.create(queued);

        CancellationToken cancellation = new CancellationToken();
        cancellations.put(runId, cancellation);
        progressStates.put(runId, new ProgressState());
        activeRuns.add(runId);

        FutureTask<Void> task = new FutureTask<>(() -> {
            execute(project, effectiveRequest, tool, queued, cancellation);
            return null;
        });
        futures.put(runId, task);
        executor.execute(task);
        return runId;
    }

    public JobRecord runAndWait(Project project, ToolRequest request) throws Exception {
        String runId = submit(project, request);
        Future<?> future = futures.get(runId);
        if (future != null) {
            future.get();
        }
        return find(runId);
    }

    public boolean cancel(String runId) {
        CancellationToken token = cancellations.get(runId);
        if (token == null) {
            // The run belongs to another process (GUI, CLI, or MCP). Mark the
            // persisted record; the owning process polls the flag and cancels.
            try {
                return jobStore.requestCancel(runId);
            } catch (SQLException ex) {
                Log.warn("Could not request cancellation for " + runId, ex);
                return false;
            }
        }
        token.cancel();
        boolean started = startedRuns.contains(runId);
        Future<?> future = futures.get(runId);
        if (future != null) {
            future.cancel(true);
        }
        if (!started) {
            // The worker never reached the running state: close the record here,
            // otherwise it would stay QUEUED forever and block project switching.
            try {
                jobStore.find(runId)
                        .filter(job -> job.status() == JobStatus.QUEUED || job.status() == JobStatus.RUNNING)
                        .ifPresent(job -> {
                            try {
                                jobStore.update(cancelledRecord(job));
                            } catch (SQLException ex) {
                                Log.warn("Could not persist cancellation for " + runId, ex);
                            }
                        });
            } catch (SQLException ex) {
                Log.warn("Could not read job " + runId + " while cancelling", ex);
            }
            cleanup(runId);
        }
        return true;
    }

    public JobRecord find(String runId) throws SQLException {
        return jobStore.find(runId).orElseThrow(() ->
                new OpenToolException("JOB_NOT_FOUND", "Unknown job: " + runId, "List recent jobs."));
    }

    public List<JobRecord> recentJobs(int limit) throws SQLException {
        return jobStore.list(limit);
    }

    public ToolRequest requestFromJob(String runId) throws SQLException, IOException {
        JobRecord job = find(runId);
        try {
            Map<String, Object> parameters = objectMapper.readValue(
                    job.paramsJson(),
                    new TypeReference<LinkedHashMap<String, Object>>() {
                    }
            );
            return new ToolRequest(job.toolId(), parameters);
        } catch (Exception ex) {
            throw new OpenToolException(
                    "JOB_PARAMS_INVALID",
                    "Stored parameters for job " + runId + " could not be read.",
                    "Check params.json in the run directory.",
                    ex
            );
        }
    }

    public String retry(Project project, String runId) throws SQLException, IOException {
        return submit(project, requestFromJob(runId));
    }

    private void execute(
            Project project,
            ToolRequest request,
            OpenTool tool,
            JobRecord queued,
            CancellationToken cancellation
    ) {
        Path logPath = queued.runDirectory().resolve("run.log");
        Instant startedAt = Instant.now();
        boolean acquired = false;
        try {
            while (!concurrency.tryAcquire(250, TimeUnit.MILLISECONDS)) {
                if (cancellation.isCancelled()) {
                    recordCancelled(queued, startedAt);
                    return;
                }
            }
            acquired = true;
            if (cancellation.isCancelled()) {
                recordCancelled(queued, null);
                return;
            }
            startedRuns.add(queued.runId());

            JobRecord running = new JobRecord(
                    queued.runId(), queued.toolId(), queued.toolVersion(), JobStatus.RUNNING,
                    queued.createdAt(), startedAt, null, 0.0, "Running",
                    queued.paramsJson(), null, null, null, queued.runDirectory()
            );
            jobStore.update(running);

            try (BufferedWriter logWriter = Files.newBufferedWriter(
                    logPath,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND
            )) {
                ToolExecutionContext context = new ToolExecutionContext(
                        queued.runId(),
                        project.root(),
                        queued.runDirectory(),
                        queued.runDirectory().resolve("outputs"),
                        message -> writeLog(logWriter, message),
                        (fraction, message) -> reportProgress(queued.runId(), fraction, message),
                        cancellation
                );
                context.log("Tool: " + tool.descriptor().id() + " " + tool.descriptor().version());
                context.log("Project: " + project.root());
                context.progress(0.03, "Preparing run manifest");

                Map<String, Object> manifest = buildManifest(project, tool, request, queued, context);
                objectMapper.writeValue(queued.runDirectory().resolve("manifest.json").toFile(), manifest);
                context.progress(0.1, "Starting task");

                ToolResult result = tool.execute(request, context);
                cancellation.throwIfCancelled();

                OutputDocuments outputs = describeOutputs(
                        tool.descriptor(),
                        result.artifacts(),
                        tool instanceof InteractiveOpenTool);
                String toolId = tool.descriptor().id();
                Map<String, Object> resultDocument = new LinkedHashMap<>();
                resultDocument.put("summary", result.summary());
                resultDocument.put("summaryKey", "result." + toolId + ".summary");
                resultDocument.put("summaryArguments", result.summaryArguments());
                resultDocument.put("detail", result.detail());
                resultDocument.put("detailKey", "result." + toolId + ".detail");
                resultDocument.put("detailArguments", result.detailArguments());
                resultDocument.put("metrics", result.metrics());
                resultDocument.put("table", result.table());
                if (!outputs.byPort().isEmpty()) {
                    resultDocument.put("outputs", outputs.byPort());
                }
                resultDocument.put("artifacts", outputs.flat());
                objectMapper.writeValue(queued.runDirectory().resolve("result.json").toFile(), resultDocument);

                Map<String, Object> manifestResult = new LinkedHashMap<>();
                manifestResult.put("summary", result.summary());
                manifestResult.put("summaryKey", "result." + toolId + ".summary");
                manifestResult.put("metrics", result.metrics());
                if (!outputs.byPort().isEmpty()) {
                    manifestResult.put("outputs", outputs.byPort());
                }
                manifestResult.put("artifacts", outputs.flat());
                manifest.put("finishedAt", Instant.now().toString());
                manifest.put("result", manifestResult);
                objectMapper.writeValue(queued.runDirectory().resolve("manifest.json").toFile(), manifest);
                String manifestJson = objectMapper.writeValueAsString(manifest);

                context.log("Completed: " + result.summary());
                reportProgress(queued.runId(), 1.0, "Completed");

                JobRecord succeeded = new JobRecord(
                        queued.runId(), queued.toolId(), queued.toolVersion(), JobStatus.SUCCEEDED,
                        queued.createdAt(), startedAt, Instant.now(), 1.0, "Completed",
                        queued.paramsJson(), manifestJson, null, null, queued.runDirectory()
                );
                jobStore.update(succeeded);
            }
        } catch (CancellationException ex) {
            recordCancelled(queued, startedAt);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            if (cancellation.isCancelled()) {
                recordCancelled(queued, startedAt);
            } else {
                recordFailure(queued, startedAt, "JOB_INTERRUPTED", "Job was interrupted.", logPath);
            }
        } catch (OpenToolException ex) {
            recordFailure(queued, startedAt, ex.code(), ex.getMessage() + " " + safeSuggestion(ex.suggestion()), logPath);
        } catch (Exception ex) {
            recordFailure(queued, startedAt, "TOOL_FAILED", rootMessage(ex), logPath);
        } finally {
            if (acquired) {
                concurrency.release();
            }
            cleanup(queued.runId());
        }
    }

    private Map<String, Object> buildManifest(
            Project project,
            OpenTool tool,
            ToolRequest request,
            JobRecord job,
            ToolExecutionContext context
    ) throws IOException {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("runId", job.runId());
        manifest.put("openToolsVersion", openToolsVersion());
        manifest.put("toolId", tool.descriptor().id());
        manifest.put("toolVersion", tool.descriptor().version());
        manifest.put("projectId", project.id());
        manifest.put("projectRoot", project.root().toString());
        manifest.put("createdAt", job.createdAt().toString());
        manifest.put("parameters", request.parameters());
        manifest.put("javaVersion", System.getProperty("java.version"));
        manifest.put("javaVendor", System.getProperty("java.vendor"));
        manifest.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version"));

        List<Map<String, Object>> inputs = new ArrayList<>();
        for (ToolParameter parameter : tool.descriptor().parameters()) {
            if (parameter.type() != ParameterType.FILE && parameter.type() != ParameterType.FILES) {
                continue;
            }
            List<Path> paths = parameter.type() == ParameterType.FILES
                    ? request.paths(parameter.id())
                    : (request.path(parameter.id()) == null
                            ? List.of() : List.of(request.path(parameter.id())));
            for (Path candidate : paths) {
                if (candidate == null) continue;
                Path path = candidate.toAbsolutePath().normalize();
                if (!Files.isRegularFile(path)) continue;
                Map<String, Object> input = new LinkedHashMap<>();
                input.put("parameter", parameter.id());
                input.put("path", path.toString());
                input.put("size", Files.size(path));
                input.put("sha256", Hashing.sha256(path));
                inputs.add(input);
                context.log("Input " + parameter.id() + ": " + path);
            }
        }
        manifest.put("inputs", inputs);
        return manifest;
    }

    private static ToolRequest withDefaults(OpenTool tool, ToolRequest request) {
        Map<String, Object> effective = new LinkedHashMap<>();
        for (ToolParameter parameter : tool.descriptor().parameters()) {
            if (parameter.defaultValue() != null) {
                effective.put(parameter.id(), parameter.defaultValue());
            }
        }
        effective.putAll(request.parameters());
        return new ToolRequest(tool.descriptor().id(), effective);
    }

    private static String openToolsVersion() {
        String version = ToolExecutionService.class.getPackage().getImplementationVersion();
        return version == null || version.isBlank() ? "development" : version;
    }

    private OutputDocuments describeOutputs(
            ToolDescriptor descriptor,
            List<OutputArtifact> artifacts,
            boolean interactive
    ) throws IOException {
        if (descriptor.outputs().isEmpty()) {
            List<Map<String, Object>> flat = new ArrayList<>();
            if (!artifacts.isEmpty() && !interactive) {
                throw new OpenToolException(
                        "OUTPUT_PORTS_NOT_DECLARED",
                        "Tool produced artifacts without declaring output ports.",
                        "Declare the ports in ToolDescriptor.outputs."
                );
            }
            OutputPort fallback = new OutputPort(
                    OutputArtifact.DEFAULT_PORT,
                    "Output",
                    "application/octet-stream",
                    Cardinality.OPTIONAL_MULTIPLE,
                    true
            );
            for (OutputArtifact artifact : artifacts) {
                flat.add(describeArtifact(artifact, fallback));
            }
            return new OutputDocuments(Map.of(), List.copyOf(flat));
        }
        Map<String, OutputPort> ports = new LinkedHashMap<>();
        for (OutputPort port : descriptor.outputs()) {
            ports.put(port.id(), port);
        }

        Map<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
        List<Map<String, Object>> flat = new ArrayList<>();
        for (OutputArtifact artifact : artifacts) {
            OutputPort port = ports.get(artifact.port());
            if (port == null) {
                throw new OpenToolException(
                        "OUTPUT_PORT_UNKNOWN",
                        "Tool produced an artifact on undeclared output port: " + artifact.port(),
                        "Declare the port in ToolDescriptor.outputs or fix the artifact port."
                );
            }
            Map<String, Object> description = describeArtifact(artifact, port);
            grouped.computeIfAbsent(port.id(), ignored -> new ArrayList<>()).add(description);
            flat.add(description);
        }

        Map<String, Object> byPort = new LinkedHashMap<>();
        for (OutputPort port : descriptor.outputs()) {
            List<Map<String, Object>> values = grouped.getOrDefault(port.id(), List.of());
            if (values.isEmpty()) {
                if (port.cardinality().requiresArtifact()) {
                    throw new OpenToolException(
                            "OUTPUT_PORT_MISSING",
                            "Tool did not produce its required output port: " + port.id(),
                            "Check the tool implementation and output path."
                    );
                }
                continue;
            }
            if (values.size() > 1 && !port.cardinality().allowsMultiple()) {
                throw new OpenToolException(
                        "OUTPUT_PORT_CARDINALITY",
                        "Output port " + port.id() + " allows at most one artifact but received "
                                + values.size() + ".",
                        "Use Cardinality.MULTIPLE, Cardinality.OPTIONAL_MULTIPLE, "
                                + "or assign distinct ports."
                );
            }
            Map<String, Object> document = new LinkedHashMap<>();
            document.put("title", port.title());
            document.put("mediaType", port.mediaType());
            document.put("cardinality", port.cardinality().name());
            document.put("primary", port.primary());
            document.put("artifacts", values);
            byPort.put(port.id(), document);
        }
        return new OutputDocuments(
                java.util.Collections.unmodifiableMap(new LinkedHashMap<>(byPort)),
                List.copyOf(flat)
        );
    }

    private Map<String, Object> describeArtifact(OutputArtifact artifact, OutputPort port) throws IOException {
        Path path = artifact.path().toAbsolutePath().normalize();
        if (!Files.isRegularFile(path)) {
            throw new OpenToolException(
                    "OUTPUT_MISSING",
                    "Tool declared a missing output: " + path,
                    "Check the task output path."
            );
        }
        String title = artifact.title() == null || artifact.title().isBlank()
                ? port.title() : artifact.title();
        Map<String, Object> description = new LinkedHashMap<>();
        description.put("port", port.id());
        description.put("title", title);
        description.put("path", path.toString());
        description.put("mediaType", artifact.mediaType());
        description.put("size", Files.size(path));
        description.put("sha256", Hashing.sha256(path));
        return description;
    }

    private record OutputDocuments(Map<String, Object> byPort, List<Map<String, Object>> flat) {
    }

    private void recordFailure(JobRecord queued, Instant startedAt, String code, String message, Path logPath) {
        String safeMessage = message == null ? "Tool run failed" : message;
        appendPlainLog(logPath, "ERROR " + code + ": " + safeMessage);
        try {
            JobRecord failed = new JobRecord(
                    queued.runId(), queued.toolId(), queued.toolVersion(), JobStatus.FAILED,
                    queued.createdAt(), startedAt, Instant.now(),
                    progressOf(queued.runId()), safeMessage,
                    queued.paramsJson(), null, code, safeMessage, queued.runDirectory()
            );
            jobStore.update(failed);
        } catch (SQLException ex) {
            Log.warn("Could not persist failed job " + queued.runId(), ex);
        }
    }

    private void recordCancelled(JobRecord queued, Instant startedAt) {
        try {
            jobStore.find(queued.runId()).ifPresent(job -> {
                if (job.status() == JobStatus.SUCCEEDED || job.status() == JobStatus.FAILED
                        || job.status() == JobStatus.CANCELLED) {
                    return;
                }
                try {
                    jobStore.update(cancelledRecord(job));
                } catch (SQLException ex) {
                    Log.warn("Could not persist cancelled job " + queued.runId(), ex);
                }
            });
        } catch (SQLException ex) {
            Log.warn("Could not read job " + queued.runId() + " while cancelling", ex);
        }
        appendPlainLog(queued.runDirectory().resolve("run.log"), "CANCELLED: Tool run cancelled.");
    }

    private JobRecord cancelledRecord(JobRecord job) {
        return new JobRecord(
                job.runId(), job.toolId(), job.toolVersion(), JobStatus.CANCELLED,
                job.createdAt(), job.startedAt(), Instant.now(),
                progressOf(job.runId()), "Cancelled",
                job.paramsJson(), job.manifestJson(), "CANCELLED", "Tool run cancelled.", job.runDirectory()
        );
    }

    private void reportProgress(String runId, double fraction, String message) {
        ProgressState state = progressStates.get(runId);
        if (state == null) {
            return;
        }
        double clamped = Math.max(0.0, Math.min(1.0, fraction));
        long now = System.nanoTime();
        synchronized (state) {
            boolean forced = clamped >= 1.0 || message != null;
            if (!forced && now - state.lastNanos < PROGRESS_THROTTLE_NANOS
                    && clamped - state.fraction < 0.01) {
                return;
            }
            state.lastNanos = now;
            state.fraction = clamped;
            state.message = message;
        }
        try {
            jobStore.updateProgress(runId, clamped, message);
        } catch (SQLException ex) {
            Log.warn("Could not persist progress for " + runId, ex);
        }
    }

    private double progressOf(String runId) {
        ProgressState state = progressStates.get(runId);
        return state == null ? 0.0 : state.fraction;
    }

    private void refreshHeartbeats() {
        if (activeRuns.isEmpty() || closing) {
            return;
        }
        try {
            jobStore.heartbeat(Set.copyOf(activeRuns), Instant.now());
        } catch (SQLException ex) {
            Log.warn("Could not refresh job heartbeats", ex);
        }
    }

    private void pollCancellationRequests() {
        if (activeRuns.isEmpty() || closing) {
            return;
        }
        for (String runId : List.copyOf(activeRuns)) {
            try {
                if (!jobStore.isCancelRequested(runId)) {
                    continue;
                }
                CancellationToken token = cancellations.get(runId);
                if (token == null) {
                    continue;
                }
                token.cancel();
                Future<?> future = futures.get(runId);
                if (future != null) {
                    future.cancel(true);
                }
            } catch (SQLException ex) {
                Log.warn("Could not poll cancellation for " + runId, ex);
            }
        }
    }

    private void cleanup(String runId) {
        activeRuns.remove(runId);
        startedRuns.remove(runId);
        cancellations.remove(runId);
        futures.remove(runId);
        progressStates.remove(runId);
    }

    private static void writeLog(BufferedWriter writer, String message) {
        try {
            writer.write("[" + Instant.now() + "] " + message);
            writer.newLine();
            writer.flush();
        } catch (IOException ex) {
            throw new OpenToolException("LOG_WRITE_FAILED", "Could not write run log.", "Check project write permissions.", ex);
        }
    }

    private static void appendPlainLog(Path logPath, String message) {
        try {
            Files.writeString(logPath, message + System.lineSeparator(),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ex) {
            Log.warn("Could not append to " + logPath, ex);
        }
    }

    private static String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    private static String safeSuggestion(String suggestion) {
        return suggestion == null || suggestion.isBlank() ? "" : "Suggestion: " + suggestion;
    }

    private static int configuredConcurrency() {
        String configured = System.getProperty("opentools.jobs.maxConcurrent");
        if (configured != null && !configured.isBlank()) {
            try {
                return Math.max(1, Math.min(16, Integer.parseInt(configured.trim())));
            } catch (NumberFormatException ignored) {
                // Fall through to the default.
            }
        }
        int processors = Runtime.getRuntime().availableProcessors();
        return Math.max(1, Math.min(4, processors / 2));
    }

    @Override
    public void close() {
        closing = true;
        heartbeatExecutor.shutdownNow();
        for (CancellationToken token : cancellations.values()) {
            token.cancel();
        }
        executor.shutdownNow();
        try {
            executor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        for (String runId : List.copyOf(activeRuns)) {
            try {
                jobStore.find(runId)
                        .filter(job -> job.status() == JobStatus.QUEUED || job.status() == JobStatus.RUNNING)
                        .ifPresent(job -> {
                            try {
                                jobStore.update(new JobRecord(
                                        job.runId(), job.toolId(), job.toolVersion(), JobStatus.FAILED,
                                        job.createdAt(), job.startedAt(), Instant.now(),
                                        progressOf(runId), "Interrupted",
                                        job.paramsJson(), job.manifestJson(), "JOB_INTERRUPTED",
                                        "The application exited before this job finished. Retry the job to run it again.",
                                        job.runDirectory()
                                ));
                            } catch (SQLException ex) {
                                Log.warn("Could not mark job " + runId + " as interrupted", ex);
                            }
                        });
            } catch (SQLException ex) {
                Log.warn("Could not read job " + runId + " while closing", ex);
            }
            cleanup(runId);
        }
    }

    private static final class ProgressState {
        private long lastNanos;
        private double fraction;
        private String message;
    }
}
