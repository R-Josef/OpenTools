package io.opentools.ui;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentools.api.tool.OutputPort;
import io.opentools.api.tool.ParameterType;
import io.opentools.api.tool.ToolDescriptor;
import io.opentools.api.tool.ToolParameter;
import io.opentools.core.tool.ToolRegistry;
import io.opentools.core.job.JobRecord;
import io.opentools.core.job.JobStatus;
import io.opentools.core.job.ToolExecutionService;
import io.opentools.core.workflow.StepOutput;
import io.opentools.core.workflow.WorkflowProblem;
import io.opentools.core.workflow.WorkflowRunStore;
import io.opentools.core.workflow.WorkflowRunSummary;
import io.opentools.core.workflow.WorkflowRunner;
import io.opentools.core.workspace.Project;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JViewport;
import javax.swing.ListSelectionModel;
import javax.swing.table.DefaultTableModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.QuadCurve2D;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * JSON workflow editor with a read-only DAG preview and a sequential GUI runner.
 */
final class WorkflowPanel extends JPanel {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TEMPLATE = """
            {
              "name": "my-workflow",
              "continueOnError": false,
              "steps": [
                {
                  "id": "step1",
                  "toolId": "fasta.stats",
                  "parameters": {"input": "data/sample.fa"}
                },
                {
                  "id": "step2",
                  "toolId": "table.preview",
                  "parameters": {"input": {"$output": "step1.out"}},
                  "dependsOn": ["step1"]
                }
              ]
            }
            """;

    private final OpenToolsGui.UiSession session;
    private final JTextArea editor = new JTextArea();
    private final WorkflowCanvas canvas = new WorkflowCanvas();
    private final JTextArea log = new JTextArea(8, 40);
    private final JTextArea problemArea = new JTextArea(6, 40);
    private final JTabbedPane bottomTabs = new JTabbedPane();
    private final JTabbedPane editorViews = new JTabbedPane();
    private final DefaultTableModel historyModel = new DefaultTableModel(
            new Object[]{"Run", "Time", "Succeeded", "Failed", "Skipped", "Steps"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JTable historyTable = new JTable(historyModel);
    private final WorkflowRunStore runStore;
    private final JTextArea stepDetails = new JTextArea(9, 30);
    private final JLabel stepElapsed = new JLabel(" ");
    private final JButton openStepRun = new JButton();
    private final JButton viewStepLog = new JButton();
    private final JButton retryStep = new JButton();
    private final Map<String, Map<String, Object>> stepResults = new LinkedHashMap<>();
    private final JList<String> saved = new JList<>();
    private final JLabel status = new JLabel();
    private final JButton examples = new JButton();
    private final JButton create = new JButton();
    private final JButton save = new JButton();
    private final JButton delete = new JButton();
    private final JButton validate = new JButton();
    private final JButton run = new JButton("Run");
    private final JButton runFrom = new JButton();
    private final JButton cancel = new JButton();
    private volatile WorkflowRunner activeRunner;
    private final JButton addStep = new JButton();
    private final JButton editStep = new JButton();
    private final JButton deleteStep = new JButton();
    private final JLabel selectedStep = new JLabel(" ");
    private WorkflowSpec current;
    private String selectedId;
    private Path currentWorkflowPath;

    WorkflowPanel(OpenToolsGui.UiSession session) {
        this.session = session;
        this.runStore = new WorkflowRunStore(session.project());
        setLayout(new BorderLayout(0, 10));
        setBorder(BorderFactory.createEmptyBorder(18, 18, 18, 18));

        JLabel title = new JLabel(session.language().text("workflows.title", "Workflows"));
        title.setFont(title.getFont().deriveFont(title.getFont().getSize2D() + 8f));
        JPanel heading = new JPanel(new BorderLayout());
        heading.add(title, BorderLayout.WEST);
        status.setText(session.language().text("workflows.status.ready", "Edit JSON, preview the DAG, then validate or run."));
        heading.add(status, BorderLayout.EAST);
        add(heading, BorderLayout.NORTH);

        JPanel workflowActions = new JPanel(new GridLayout(0, 2, 4, 4));
        JPanel stepActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        stepActions.setBorder(BorderFactory.createTitledBorder(
                session.language().text("workflows.step_tools", "Step editing")));
        examples.setText(session.language().text("workflows.examples", "Examples..."));
        create.setText(session.language().text("workflows.new", "New"));
        save.setText(session.language().text("workflows.save", "Save"));
        delete.setText(session.language().text("workflows.delete", "Delete"));
        validate.setText(session.language().text("workflows.validate", "Validate"));
        run.setText(session.language().text("workflows.run", "Run"));
        runFrom.setText(session.language().text("workflows.run_from", "Run from here"));
        runFrom.setEnabled(false);
        cancel.setText(session.language().text("workflows.cancel", "Cancel"));
        cancel.setEnabled(false);
        addStep.setText(session.language().text("workflows.add_step", "Add step"));
        editStep.setText(session.language().text("workflows.edit_step", "Edit step"));
        deleteStep.setText(session.language().text("workflows.delete_step", "Delete step"));
        editStep.setEnabled(false);
        deleteStep.setEnabled(false);
        workflowActions.add(examples);
        workflowActions.add(create);
        workflowActions.add(save);
        workflowActions.add(delete);
        workflowActions.add(validate);
        workflowActions.add(run);
        workflowActions.add(runFrom);
        workflowActions.add(cancel);
        stepActions.add(addStep);
        stepActions.add(editStep);
        stepActions.add(deleteStep);
        stepActions.add(selectedStep);

        saved.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        saved.setBorder(BorderFactory.createTitledBorder(session.language().text("workflows.saved", "Saved workflows")));
        saved.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) {
                loadSelected();
            }
        });
        JScrollPane savedScroll = new JScrollPane(saved);
        savedScroll.setPreferredSize(new Dimension(210, 100));
        JPanel leftPanel = new JPanel(new BorderLayout(0, 6));
        leftPanel.add(savedScroll, BorderLayout.CENTER);
        leftPanel.add(workflowActions, BorderLayout.SOUTH);
        leftPanel.setPreferredSize(new Dimension(230, 100));

        editor.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        editor.setText(TEMPLATE);
        editor.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { preview(); }
            @Override public void removeUpdate(DocumentEvent event) { preview(); }
            @Override public void changedUpdate(DocumentEvent event) { preview(); }
        });
        JScrollPane editorScroll = new JScrollPane(editor);
        editorScroll.setBorder(BorderFactory.createEmptyBorder());
        JScrollPane canvasScroll = new JScrollPane(canvas);
        canvasScroll.setBorder(BorderFactory.createEmptyBorder());
        stepDetails.setEditable(false);
        stepDetails.setLineWrap(true);
        stepDetails.setWrapStyleWord(true);
        stepDetails.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        stepDetails.setText(session.language().text(
                "workflows.details.empty", "Select a step to inspect its run."));
        openStepRun.setText(session.language().text("workflows.details.open_run", "Open run folder"));
        viewStepLog.setText(session.language().text("workflows.details.log", "View log"));
        retryStep.setText(session.language().text("workflows.details.retry", "Retry step"));
        openStepRun.setEnabled(false);
        viewStepLog.setEnabled(false);
        retryStep.setEnabled(false);
        openStepRun.addActionListener(ignored -> openSelectedRun());
        viewStepLog.addActionListener(ignored -> openSelectedLog());
        retryStep.addActionListener(ignored -> retrySelectedStep());
        stepElapsed.setForeground(new java.awt.Color(96, 102, 108));
        JPanel detailButtons = new JPanel(new GridLayout(0, 1, 4, 4));
        detailButtons.add(openStepRun);
        detailButtons.add(viewStepLog);
        detailButtons.add(retryStep);
        JPanel detailFooter = new JPanel(new BorderLayout(0, 4));
        detailFooter.add(stepElapsed, BorderLayout.NORTH);
        detailFooter.add(detailButtons, BorderLayout.CENTER);
        JPanel detailPanel = new JPanel(new BorderLayout(0, 6));
        detailPanel.setBorder(BorderFactory.createTitledBorder(session.language().text(
                "workflows.details.title", "Step details")));
        detailPanel.setPreferredSize(new Dimension(310, 100));
        detailPanel.add(new JScrollPane(stepDetails), BorderLayout.CENTER);
        detailPanel.add(detailFooter, BorderLayout.SOUTH);
        JPanel canvasTools = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        JButton zoomOut = new JButton("−");
        JButton zoomReset = new JButton("100%");
        JButton zoomIn = new JButton("+");
        zoomOut.setToolTipText(session.language().text("workflows.zoom.out", "Zoom out"));
        zoomReset.setToolTipText(session.language().text("workflows.zoom.reset", "Reset zoom"));
        zoomIn.setToolTipText(session.language().text("workflows.zoom.in", "Zoom in"));
        zoomOut.addActionListener(ignored -> canvas.zoomOut());
        zoomReset.addActionListener(ignored -> canvas.resetZoom());
        zoomIn.addActionListener(ignored -> canvas.zoomIn());
        canvasTools.add(zoomOut);
        canvasTools.add(zoomReset);
        canvasTools.add(zoomIn);
        canvasTools.add(new JLabel(session.language().text(
                "workflows.zoom.hint", "Ctrl+wheel zooms; middle-drag pans")));
        JPanel canvasView = new JPanel(new BorderLayout(6, 4));
        canvasView.add(canvasTools, BorderLayout.NORTH);
        canvasView.add(canvasScroll, BorderLayout.CENTER);
        canvasView.add(detailPanel, BorderLayout.EAST);
        editorViews.addTab(session.language().text("workflows.preview", "DAG preview"), canvasView);
        editorViews.addTab(session.language().text("workflows.editor", "Workflow JSON"), editorScroll);
        editorViews.setTabLayoutPolicy(JTabbedPane.WRAP_TAB_LAYOUT);
        JPanel rightPanel = new JPanel(new BorderLayout(0, 6));
        rightPanel.add(editorViews, BorderLayout.CENTER);
        rightPanel.add(stepActions, BorderLayout.SOUTH);
        JSplitPane main = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPanel, rightPanel);
        main.setResizeWeight(0.18);
        add(main, BorderLayout.CENTER);

        log.setEditable(false);
        log.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        problemArea.setEditable(false);
        problemArea.setLineWrap(true);
        problemArea.setWrapStyleWord(true);
        problemArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        problemArea.setText(session.language().text("workflows.problems.none", "No problems."));
        JScrollPane logScroll = new JScrollPane(log);
        logScroll.setBorder(BorderFactory.createEmptyBorder());
        JScrollPane problemScroll = new JScrollPane(problemArea);
        problemScroll.setBorder(BorderFactory.createEmptyBorder());
        bottomTabs.addTab(session.language().text("workflows.log", "Run log"), logScroll);
        bottomTabs.addTab(session.language().text("workflows.problems", "Problems"), problemScroll);
        historyTable.setFillsViewportHeight(true);
        historyTable.setRowHeight(24);
        JScrollPane historyScroll = new JScrollPane(historyTable);
        historyScroll.setBorder(BorderFactory.createEmptyBorder());
        bottomTabs.addTab(session.language().text("workflows.history", "History"), historyScroll);
        JPanel bottom = new JPanel(new BorderLayout(0, 8));
        bottom.add(bottomTabs, BorderLayout.CENTER);
        bottom.setPreferredSize(new Dimension(0, 120));
        add(bottom, BorderLayout.SOUTH);

        canvas.setLayoutListener(this::saveLayoutIfPossible);
        examples.addActionListener(ignored -> chooseExample());
        create.addActionListener(ignored -> {
            editor.setText(TEMPLATE);
            current = null;
            currentWorkflowPath = null;
            canvas.clearPositions();
            clearHistory();
            editorViews.setSelectedIndex(0);
            status.setText(session.language().text("workflows.status.new", "New workflow template loaded."));
        });
        save.addActionListener(ignored -> saveWorkflow());
        delete.addActionListener(ignored -> deleteWorkflow());
        validate.addActionListener(ignored -> validateWorkflow(true));
        run.addActionListener(ignored -> runWorkflow());
        runFrom.addActionListener(ignored -> runFromSelected());
        cancel.addActionListener(ignored -> cancelWorkflow());
        addStep.addActionListener(ignored -> addStep());
        editStep.addActionListener(ignored -> editStep());
        deleteStep.addActionListener(ignored -> deleteStep());
        canvas.setSelectionListener(id -> {
            selectedId = id;
            selectedStep.setText(id == null ? " " : session.language().text(
                    "workflows.selected", "Selected: {0}", id));
            editStep.setEnabled(id != null);
            deleteStep.setEnabled(id != null);
            runFrom.setEnabled(id != null);
            showStepDetails(id);
        });
        canvas.setConnectionListener(connection -> connectSteps(connection.sourceId(), connection.targetId()));
        refreshSaved();
        preview();
    }

    void rebind() {
        saved.clearSelection();
        clearHistory();
        refreshSaved();
        preview();
        editorViews.setSelectedIndex(0);
    }

    private void chooseExample() {
        List<WorkflowExamples.Example> available = WorkflowExamples.all();
        String[] names = available.stream().map(WorkflowExamples.Example::name).toArray(String[]::new);
        String choice = (String) JOptionPane.showInputDialog(
                this,
                session.language().text("workflows.examples.choose", "Choose an example workflow:"),
                session.language().text("workflows.examples", "Examples..."),
                JOptionPane.PLAIN_MESSAGE,
                null,
                names,
                names.length == 0 ? null : names[0]
        );
        if (choice == null) {
            return;
        }
        available.stream()
                .filter(example -> example.name().equals(choice))
                .findFirst()
                .ifPresent(example -> {
                    current = null;
                    currentWorkflowPath = null;
                    saved.clearSelection();
                    canvas.select(null);
                    selectedId = null;
                    clearHistory();
                    editor.setText(example.json());
                    canvas.clearPositions();
                    editorViews.setSelectedIndex(0);
                    status.setText(session.language().text(
                            "workflows.status.example", "Example workflow loaded: {0}", example.name()));
                });
    }

    private void refreshSaved() {
        Path directory = session.project().root().resolve("workflows");
        List<String> names = new ArrayList<>();
        if (Files.isDirectory(directory)) {
            try (Stream<Path> files = Files.list(directory)) {
                files.filter(path -> {
                            String file = path.getFileName().toString();
                            return file.endsWith(".json") && !file.endsWith(".layout.json");
                        })
                        .map(path -> path.getFileName().toString().replaceFirst("\\.json$", ""))
                        .sorted()
                        .forEach(names::add);
            } catch (Exception ex) {
                status.setText(ex.getMessage());
            }
        }
        saved.setListData(names.toArray(String[]::new));
        saved.setToolTipText(directory.toString());
    }

    private void loadSelected() {
        String name = saved.getSelectedValue();
        if (name == null) {
            return;
        }
        try {
            currentWorkflowPath = session.project().root().resolve("workflows").resolve(name + ".json");
            clearHistory();
            editor.setText(Files.readString(currentWorkflowPath, StandardCharsets.UTF_8));
            preview();
            loadLayout(currentWorkflowPath);
            editorViews.setSelectedIndex(0);
            loadHistory();
        } catch (Exception ex) {
            status.setText(ex.getMessage());
        }
    }

    private void saveWorkflow() {
        try {
            WorkflowSpec spec = parse(editor.getText());
            Path directory = session.project().root().resolve("workflows");
            Files.createDirectories(directory);
            Path target = directory.resolve(spec.name().replaceAll("[^A-Za-z0-9._-]+", "-") + ".json");
            Files.writeString(target, editor.getText(), StandardCharsets.UTF_8);
            currentWorkflowPath = target;
            saveLayout(target);
            refreshSaved();
            saved.setSelectedValue(target.getFileName().toString().replaceFirst("\\.json$", ""), true);
            status.setText(session.language().text("workflows.status.saved", "Saved: {0}", target.getFileName()));
        } catch (Exception ex) {
            status.setText(session.language().text("workflows.status.invalid", "Invalid workflow: {0}", ex.getMessage()));
        }
    }

    private void deleteWorkflow() {
        String name = saved.getSelectedValue();
        if (name == null) {
            return;
        }
        try {
            Path workflow = session.project().root().resolve("workflows").resolve(name + ".json");
            Files.deleteIfExists(workflow);
            Files.deleteIfExists(layoutPath(workflow));
            if (workflow.equals(currentWorkflowPath)) {
                currentWorkflowPath = null;
            }
            refreshSaved();
            status.setText(session.language().text("workflows.status.deleted", "Deleted: {0}", name));
        } catch (Exception ex) {
            status.setText(ex.getMessage());
        }
    }

    private static Path layoutPath(Path workflow) {
        String name = workflow.getFileName().toString();
        String base = name.endsWith(".json") ? name.substring(0, name.length() - 5) : name;
        return workflow.resolveSibling(base + ".layout.json");
    }

    private void saveLayout(Path workflow) {
        if (workflow == null) {
            return;
        }
        try {
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("zoom", canvas.zoom());
            Map<String, Object> positions = new LinkedHashMap<>();
            for (Map.Entry<String, Point> entry : canvas.positions().entrySet()) {
                positions.put(entry.getKey(), Map.of(
                        "x", entry.getValue().x,
                        "y", entry.getValue().y));
            }
            root.put("positions", positions);
            JSON.writerWithDefaultPrettyPrinter().writeValue(layoutPath(workflow).toFile(), root);
        } catch (Exception ex) {
            status.setText(ex.getMessage());
        }
    }

    private void loadLayout(Path workflow) {
        if (workflow == null) {
            return;
        }
        Path layout = layoutPath(workflow);
        if (!Files.isRegularFile(layout)) {
            return;
        }
        try {
            JsonNode root = JSON.readTree(layout.toFile());
            Map<String, Point> positions = new LinkedHashMap<>();
            root.path("positions").fields().forEachRemaining(entry -> {
                JsonNode value = entry.getValue();
                positions.put(entry.getKey(), new Point(
                        value.path("x").asInt(30),
                        value.path("y").asInt(30)));
            });
            canvas.setPositions(positions);
            if (root.has("zoom")) {
                canvas.setZoom(root.path("zoom").asDouble(1.0));
            }
        } catch (Exception ex) {
            status.setText(ex.getMessage());
        }
    }

    private void saveLayoutIfPossible() {
        saveLayout(currentWorkflowPath);
    }

    private boolean validateWorkflow(boolean updateStatus) {
        try {
            WorkflowSpec spec = parse(editor.getText());
            List<WorkflowProblem> problems = WorkflowRunner.problems(coreSpec(spec), session.registry());
            current = spec;
            canvas.setSpec(spec);
            updateCanvasPorts(spec);
            refreshCanvasStatuses();
            applyProblems(problems);
            if (!problems.isEmpty()) {
                if (updateStatus) {
                    status.setText(session.language().text(
                            "workflows.status.problems", "Invalid workflow: {0} problem(s).", problems.size()));
                }
                return false;
            }
            if (updateStatus) {
                status.setText(session.language().text("workflows.status.valid", "Valid workflow: {0} steps.", spec.steps().size()));
            }
            return true;
        } catch (Exception ex) {
            canvas.setError(ex.getMessage());
            showProblemText(ex.getMessage());
            if (updateStatus) {
                status.setText(session.language().text("workflows.status.invalid", "Invalid workflow: {0}", ex.getMessage()));
            }
            return false;
        }
    }

    private void preview() {
        try {
            clearProblems();
            clearRunState();
            WorkflowSpec spec = parse(editor.getText());
            topologicalOrder(spec);
            current = spec;
            canvas.setSpec(spec);
            updateCanvasPorts(spec);
        } catch (Exception ex) {
            canvas.setError(ex.getMessage());
        }
    }

    private void applyProblems(List<WorkflowProblem> problems) {
        Map<String, String> byStep = new LinkedHashMap<>();
        StringBuilder text = new StringBuilder();
        for (WorkflowProblem problem : problems) {
            String prefix = problem.stepId().isBlank()
                    ? session.language().text("workflows.problems.workflow", "Workflow")
                    : problem.stepId();
            text.append(prefix).append(": ").append(problem.message()).append('\n');
            if (!problem.stepId().isBlank()) {
                byStep.merge(problem.stepId(), problem.message(), (first, second) -> first + "\n" + second);
            }
        }
        problemArea.setText(text.isEmpty()
                ? session.language().text("workflows.problems.none", "No problems.")
                : text.toString().stripTrailing());
        problemArea.setCaretPosition(0);
        canvas.setProblems(byStep);
        if (!problems.isEmpty()) {
            bottomTabs.setSelectedIndex(1);
        }
    }

    private void clearProblems() {
        problemArea.setText(session.language().text("workflows.problems.none", "No problems."));
        canvas.setProblems(Map.of());
    }

    private void showProblemText(String message) {
        problemArea.setText(message == null ? "" : message);
        problemArea.setCaretPosition(0);
        bottomTabs.setSelectedIndex(1);
    }

    private void addStep() {
        try {
            WorkflowSpec spec = parse(editor.getText());
            topologicalOrder(spec);
            Step step = stepDialog(spec, new Step(uniqueId(spec), "fasta.stats", Map.of(), List.of()));
            if (step == null) return;
            List<Step> steps = new ArrayList<>(spec.steps());
            steps.add(step);
            applySpec(new WorkflowSpec(spec.name(), spec.continueOnError(), steps));
        } catch (Exception ex) {
            status.setText(session.language().text("workflows.status.invalid", "Invalid workflow: {0}", ex.getMessage()));
        }
    }

    private void editStep() {
        try {
            WorkflowSpec spec = parse(editor.getText());
            Step existing = spec.steps().stream()
                    .filter(step -> step.id().equals(selectedId)).findFirst().orElse(null);
            if (existing == null) return;
            Step changed = stepDialog(spec, existing);
            if (changed == null) return;
            List<Step> steps = spec.steps().stream()
                    .map(step -> step.id().equals(existing.id()) ? changed : step)
                    .toList();
            applySpec(new WorkflowSpec(spec.name(), spec.continueOnError(), steps));
            canvas.select(changed.id());
        } catch (Exception ex) {
            status.setText(session.language().text("workflows.status.invalid", "Invalid workflow: {0}", ex.getMessage()));
        }
    }

    private void deleteStep() {
        try {
            WorkflowSpec spec = parse(editor.getText());
            Step existing = spec.steps().stream()
                    .filter(step -> step.id().equals(selectedId)).findFirst().orElse(null);
            if (existing == null) return;
            List<Step> steps = spec.steps().stream()
                    .filter(step -> !step.id().equals(existing.id()))
                    .map(step -> new Step(step.id(), step.toolId(), step.parameters(),
                            step.dependsOn().stream().filter(id -> !id.equals(existing.id())).toList(),
                            step.retry(), step.timeoutSeconds(), step.continueOnError(), step.when()))
                    .toList();
            selectedId = null;
            applySpec(new WorkflowSpec(spec.name(), spec.continueOnError(), steps));
        } catch (Exception ex) {
            status.setText(session.language().text("workflows.status.invalid", "Invalid workflow: {0}", ex.getMessage()));
        }
    }

    private Step stepDialog(WorkflowSpec spec, Step initial) {
        return WorkflowStepDialog.show(
                this,
                spec,
                initial,
                session.registry(),
                session.language(),
                session.toolText()
        );
    }

    private void updateCanvasPorts(WorkflowSpec spec) {
        Map<String, List<OutputPort>> ports = new LinkedHashMap<>();
        for (Step step : spec.steps()) {
            session.registry().find(step.toolId())
                    .ifPresent(tool -> ports.put(step.id(), tool.descriptor().outputs()));
        }
        canvas.setPorts(ports);
    }

    private void connectSteps(String sourceId, String targetId) {
        if (current == null || sourceId.equals(targetId)) {
            return;
        }
        Step source = findStep(sourceId);
        Step target = findStep(targetId);
        if (source == null || target == null) {
            return;
        }
        ToolDescriptor sourceTool = session.registry().find(source.toolId()).map(tool -> tool.descriptor()).orElse(null);
        ToolDescriptor targetTool = session.registry().find(target.toolId()).map(tool -> tool.descriptor()).orElse(null);
        if (sourceTool == null || targetTool == null) {
            return;
        }
        OutputPort port = choosePort(sourceTool.outputs());
        if (port == null) {
            return;
        }
        List<ToolParameter> parameters = targetTool.parameters().stream()
                .filter(parameter -> canBind(parameter.type()))
                .toList();
        if (parameters.isEmpty()) {
            JOptionPane.showMessageDialog(
                    this,
                    language("workflows.connect.no_parameters",
                            "The target step has no file parameter that can accept an output."),
                    language("workflows.connect.title", "Connect output"),
                    JOptionPane.INFORMATION_MESSAGE
            );
            return;
        }
        ToolParameter parameter = chooseParameter(parameters);
        if (parameter == null) {
            return;
        }
        Object existing = target.parameters().get(parameter.id());
        if (isReference(existing)) {
            int replace = JOptionPane.showConfirmDialog(
                    this,
                    language("workflows.connect.replace",
                            "Replace the existing reference on {0}?", parameter.id()),
                    language("workflows.connect.title", "Connect output"),
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.QUESTION_MESSAGE
            );
            if (replace != JOptionPane.YES_OPTION) {
                return;
            }
        }
        Map<String, Object> reference = new LinkedHashMap<>();
        reference.put("$output", source.id() + "." + port.id());
        if (port.cardinality().allowsMultiple()
                && parameter.type() != ParameterType.FILES) {
            reference.put("index", 0);
        }
        Map<String, Object> values = new LinkedHashMap<>(target.parameters());
        values.put(parameter.id(), reference);
        Step updated = new Step(target.id(), target.toolId(), values, target.dependsOn(),
                target.retry(), target.timeoutSeconds(), target.continueOnError(), target.when());
        List<Step> steps = current.steps().stream()
                .map(step -> step.id().equals(target.id()) ? updated : step)
                .toList();
        try {
            applySpec(new WorkflowSpec(current.name(), current.continueOnError(), steps));
            validateWorkflow(false);
        } catch (Exception ex) {
            status.setText(ex.getMessage());
        }
    }

    private Step findStep(String id) {
        return current == null ? null : current.steps().stream()
                .filter(step -> step.id().equals(id))
                .findFirst()
                .orElse(null);
    }

    private OutputPort choosePort(List<OutputPort> ports) {
        if (ports.isEmpty()) {
            return null;
        }
        if (ports.size() == 1) {
            return ports.get(0);
        }
        String[] labels = ports.stream()
                .map(port -> port.title() + " · " + port.id() + " · " + port.cardinality())
                .toArray(String[]::new);
        String selected = (String) JOptionPane.showInputDialog(
                this,
                language("workflows.connect.port", "Choose output port for the connection:"),
                language("workflows.connect.title", "Connect output"),
                JOptionPane.PLAIN_MESSAGE,
                null,
                labels,
                labels[0]
        );
        if (selected == null) {
            return null;
        }
        for (int index = 0; index < labels.length; index++) {
            if (labels[index].equals(selected)) {
                return ports.get(index);
            }
        }
        return null;
    }

    private ToolParameter chooseParameter(List<ToolParameter> parameters) {
        if (parameters.size() == 1) {
            return parameters.get(0);
        }
        String[] labels = parameters.stream()
                .map(parameter -> parameter.id() + " · " + parameter.title())
                .toArray(String[]::new);
        String selected = (String) JOptionPane.showInputDialog(
                this,
                language("workflows.connect.parameter", "Choose the target parameter:"),
                language("workflows.connect.title", "Connect output"),
                JOptionPane.PLAIN_MESSAGE,
                null,
                labels,
                labels[0]
        );
        if (selected == null) {
            return null;
        }
        for (int index = 0; index < labels.length; index++) {
            if (labels[index].equals(selected)) {
                return parameters.get(index);
            }
        }
        return null;
    }

    private static boolean canBind(ParameterType type) {
        return switch (type) {
            case FILE, FILES, STRING, TEXT -> true;
            default -> false;
        };
    }

    private static boolean isReference(Object value) {
        return value instanceof Map<?, ?> map
                && (map.containsKey("$output") || map.containsKey("$metric") || map.containsKey("$runId"));
    }

    private void applySpec(WorkflowSpec spec) throws Exception {
        topologicalOrder(spec);
        current = spec;
        editor.setText(JSON.writerWithDefaultPrettyPrinter().writeValueAsString(spec));
        canvas.setSpec(spec);
        updateCanvasPorts(spec);
        selectedId = spec.steps().stream().anyMatch(step -> step.id().equals(selectedId))
                ? selectedId : null;
        canvas.select(selectedId);
        status.setText(session.language().text("workflows.status.visual",
                "Visual edit applied: {0} steps.", spec.steps().size()));
    }

    private static String uniqueId(WorkflowSpec spec) {
        int index = spec.steps().size() + 1;
        while (true) {
            String candidate = "step" + index;
            if (spec.steps().stream().noneMatch(step -> step.id().equals(candidate))) return candidate;
            index++;
        }
    }

    private void runWorkflow() {
        if (!validateWorkflow(true)) {
            return;
        }
        startRun(current, Map.of(), null);
    }

    private void runFromSelected() {
        if (selectedId == null || current == null) {
            return;
        }
        if (!validateWorkflow(true)) {
            return;
        }
        WorkflowSpec spec = current;
        Map<String, StepOutput> seed = new LinkedHashMap<>();
        try {
            WorkflowRunner reader = new WorkflowRunner(
                    session.registry(), session.execution(), session.project());
            for (String id : WorkflowRunner.upstreamSteps(coreSpec(spec), selectedId)) {
                Step source = findStep(id);
                Map<String, Object> result = stepResults.get(id);
                String status = result == null ? "" : String.valueOf(result.getOrDefault("status", ""));
                String runId = result == null ? "" : String.valueOf(result.getOrDefault("runId", ""));
                if (source == null || !"SUCCEEDED".equals(status) || runId.isBlank()) {
                    throw new IllegalStateException(language(
                            "workflows.run_from.upstream",
                            "Upstream step {0} has no successful run to reuse.", id));
                }
                ToolDescriptor descriptor = session.registry().find(source.toolId())
                        .orElseThrow(() -> new IllegalStateException("Tool is no longer registered: " + source.toolId()))
                        .descriptor();
                seed.put(id, reader.readStepOutput(runId, descriptor));
            }
            startRun(spec, seed, selectedId);
        } catch (Exception ex) {
            status.setText(ex.getMessage());
            log("RUN FROM FAILED: " + ex.getMessage());
        }
    }

    private void startRun(WorkflowSpec spec, Map<String, StepOutput> seed, String startStepId) {
        run.setEnabled(false);
        setEditingEnabled(false);
        log.setText("");
        if (startStepId == null) {
            clearRunState();
        } else {
            refreshCanvasStatuses();
        }
        ToolExecutionService execution = session.execution();
        ToolRegistry registry = session.registry();
        Project project = session.project();
        WorkflowRunner runner = new WorkflowRunner(registry, execution, project);
        activeRunner = runner;
        cancel.setEnabled(true);
        Thread.ofVirtual().start(() -> {
            try {
                Map<String, Object> result = runner.run(
                        coreSpec(spec),
                        (descriptor, parameters) -> resolveProjectPaths(descriptor, parameters, project),
                        new WorkflowRunner.Listener() {
                            @Override
                            public void stepStarted(String id) {
                                SwingUtilities.invokeLater(() -> {
                                    log(id + " RUNNING");
                                    canvas.setStepProgress(id, 0, "RUNNING");
                                });
                            }

                            @Override
                            public void stepProgress(String id, double fraction, String message) {
                                SwingUtilities.invokeLater(() ->
                                        canvas.setStepProgress(id, fraction, message));
                            }

                            @Override
                            public void stepFinished(String id, String status) {
                                SwingUtilities.invokeLater(() -> log(id + " " + status));
                            }
                        },
                        seed,
                        startStepId
                );
                SwingUtilities.invokeLater(() -> {
                    if (startStepId == null) {
                        applyResult(result);
                    } else {
                        applyPartialResult(result, startStepId);
                    }
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    status.setText(session.language().text("workflows.status.invalid",
                            "Invalid workflow: {0}", ex.getMessage()));
                    log("FAILED: " + ex.getMessage());
                });
            } finally {
                SwingUtilities.invokeLater(() -> {
                    activeRunner = null;
                    cancel.setEnabled(false);
                    run.setEnabled(true);
                    setEditingEnabled(true);
                });
            }
        });
    }

    private void setEditingEnabled(boolean enabled) {
        editor.setEnabled(enabled);
        canvas.setInteractionEnabled(enabled);
        saved.setEnabled(enabled);
        create.setEnabled(enabled);
        save.setEnabled(enabled);
        delete.setEnabled(enabled);
        validate.setEnabled(enabled);
        addStep.setEnabled(enabled);
        editStep.setEnabled(enabled && selectedId != null);
        deleteStep.setEnabled(enabled && selectedId != null);
        runFrom.setEnabled(enabled && selectedId != null);
    }

    private void cancelWorkflow() {
        WorkflowRunner runner = activeRunner;
        if (runner == null) {
            return;
        }
        runner.cancel();
        cancel.setEnabled(false);
        status.setText(session.language().text("workflows.status.cancelling", "Cancelling..."));
    }

    private void applyResult(Map<String, Object> result) {
        stepResults.clear();
        Object steps = result.get("steps");
        if (steps instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> step = stringMap(item);
                if (!step.isEmpty()) {
                    stepResults.put(String.valueOf(step.get("id")), step);
                }
            }
        }
        refreshCanvasStatuses();
        if (selectedId != null) {
            showStepDetails(selectedId);
        }
        long succeeded = number(result.get("succeeded"));
        long failed = number(result.get("failed"));
        long skipped = number(result.get("skipped"));
        loadHistory();
        status.setText(session.language().text("workflows.status.finished",
                "Workflow finished: {0} succeeded, {1} failed, {2} skipped.",
                succeeded, failed, skipped));
    }

    private void loadHistory() {
        historyModel.setRowCount(0);
        if (current == null) {
            return;
        }
        try {
            for (WorkflowRunSummary summary : runStore.list(current.name(), 20)) {
                StringBuilder steps = new StringBuilder();
                for (Map<String, Object> step : summary.steps()) {
                    if (!steps.isEmpty()) {
                        steps.append("  ");
                    }
                    steps.append(step.get("id")).append(':').append(step.get("status"));
                }
                String label = summary.runId().substring(0, Math.min(8, summary.runId().length()));
                if (summary.startedFrom() != null && !summary.startedFrom().isBlank()) {
                    label += " ← " + summary.startedFrom();
                }
                if (summary.cancelled()) {
                    label += " (cancelled)";
                }
                String time = summary.finishedAt();
                if (time.length() >= 19) {
                    time = time.substring(11, 19);
                }
                historyModel.addRow(new Object[]{
                        label,
                        time,
                        summary.succeeded(),
                        summary.failed(),
                        summary.skipped(),
                        steps.toString()
                });
            }
        } catch (Exception ex) {
            historyModel.addRow(new Object[]{"-", "-", 0, 0, 0, ex.getMessage()});
        }
    }

    private void clearHistory() {
        historyModel.setRowCount(0);
    }

    private void applyPartialResult(Map<String, Object> result, String startStepId) {
        Object steps = result.get("steps");
        if (steps instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> step = stringMap(item);
                if (!step.isEmpty()) {
                    stepResults.put(String.valueOf(step.get("id")), step);
                }
            }
        }
        refreshCanvasStatuses();
        if (selectedId != null) {
            showStepDetails(selectedId);
        }
        long succeeded = number(result.get("succeeded"));
        long failed = number(result.get("failed"));
        long skipped = number(result.get("skipped"));
        loadHistory();
        status.setText(language("workflows.status.from_finished",
                "Run from {0}: {1} succeeded, {2} failed, {3} skipped.",
                startStepId, succeeded, failed, skipped));
    }

    private void refreshCanvasStatuses() {
        Map<String, String> statuses = new LinkedHashMap<>();
        Map<String, String> meta = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> entry : stepResults.entrySet()) {
            Map<String, Object> step = entry.getValue();
            String state = String.valueOf(step.get("status"));
            statuses.put(entry.getKey(), state);
            String runId = String.valueOf(step.getOrDefault("runId", ""));
            int outputs = countOutputs(step.get("outputs"));
            StringBuilder text = new StringBuilder(state);
            if (!runId.isBlank()) {
                text.append(" · ").append(runId, 0, Math.min(8, runId.length()));
            }
            if (outputs > 0) {
                text.append(" · ").append(outputs).append(" out");
            }
            meta.put(entry.getKey(), text.toString());
        }
        canvas.setStatuses(statuses);
        canvas.setMeta(meta);
    }

    private void showStepDetails(String id) {
        String stepId = id == null ? selectedId : id;
        if (stepId == null) {
            clearStepDetails();
            return;
        }
        Step step = current == null ? null : current.steps().stream()
                .filter(candidate -> candidate.id().equals(stepId))
                .findFirst()
                .orElse(null);
        if (step == null) {
            clearStepDetails();
            return;
        }
        Map<String, Object> result = stepResults.get(stepId);
        StringBuilder text = new StringBuilder();
        text.append(language("workflows.details.step", "Step: {0}", stepId)).append('\n');
        text.append(language("workflows.details.tool", "Tool: {0}", step.toolId())).append('\n');
        if (result == null) {
            text.append(language("workflows.details.not_run", "No run recorded."));
            stepDetails.setText(text.toString());
            stepElapsed.setText(" ");
            openStepRun.setEnabled(false);
            viewStepLog.setEnabled(false);
            retryStep.setEnabled(false);
            return;
        }
        String state = String.valueOf(result.getOrDefault("status", ""));
        String runId = String.valueOf(result.getOrDefault("runId", ""));
        text.append(language("workflows.details.status", "Status: {0}", state)).append('\n');
        if (!runId.isBlank()) {
            text.append(language("workflows.details.run", "Run: {0}", runId)).append('\n');
        }
        Object error = result.get("errorMessage");
        if (error != null && !String.valueOf(error).isBlank()) {
            text.append(language("workflows.details.error", "Error: {0}", error)).append('\n');
        }
        text.append(language("workflows.details.outputs", "Outputs:")).append('\n');
        appendOutputs(text, result.get("outputs"));
        stepDetails.setText(text.toString());
        stepDetails.setCaretPosition(0);
        openStepRun.setEnabled(!runId.isBlank());
        viewStepLog.setEnabled(!runId.isBlank());
        retryStep.setEnabled(!runId.isBlank() && !"SUCCEEDED".equals(state));
        stepElapsed.setText(" ");
        if (!runId.isBlank()) {
            loadElapsed(stepId, runId);
        }
    }

    private void appendOutputs(StringBuilder text, Object outputs) {
        if (outputs instanceof Map<?, ?> ports && !ports.isEmpty()) {
            for (Map.Entry<?, ?> entry : ports.entrySet()) {
                Map<String, Object> port = stringMap(entry.getValue());
                String title = String.valueOf(port.getOrDefault("title", entry.getKey()));
                text.append("  ").append(entry.getKey()).append(" · ").append(title).append('\n');
                Object artifacts = port.get("artifacts");
                if (artifacts instanceof List<?> list) {
                    for (Object item : list) {
                        Map<String, Object> artifact = stringMap(item);
                        String path = String.valueOf(artifact.getOrDefault("path", ""));
                        if (!path.isBlank()) {
                            text.append("    ").append(path).append('\n');
                        }
                    }
                }
            }
        } else {
            text.append("  ").append(language("workflows.details.no_outputs", "No outputs recorded.")).append('\n');
        }
    }

    private void loadElapsed(String id, String runId) {
        ToolExecutionService execution = session.execution();
        Thread.ofVirtual().start(() -> {
            try {
                JobRecord job = execution.find(runId);
                String elapsed = elapsed(job);
                SwingUtilities.invokeLater(() -> {
                    if (id.equals(selectedId)) {
                        stepElapsed.setText(language("workflows.details.elapsed", "Elapsed: {0}", elapsed));
                    }
                });
            } catch (Exception ignored) {
                // The run may have been removed while the panel was open.
            }
        });
    }

    private void clearStepDetails() {
        stepDetails.setText(session.language().text(
                "workflows.details.empty", "Select a step to inspect its run."));
        stepElapsed.setText(" ");
        openStepRun.setEnabled(false);
        viewStepLog.setEnabled(false);
        retryStep.setEnabled(false);
    }

    private void clearRunState() {
        stepResults.clear();
        canvas.setStatuses(Map.of());
        canvas.setMeta(Map.of());
        clearStepDetails();
    }

    private void openSelectedRun() {
        Map<String, Object> result = selectedId == null ? null : stepResults.get(selectedId);
        String runId = result == null ? "" : String.valueOf(result.getOrDefault("runId", ""));
        if (runId.isBlank()) {
            return;
        }
        try {
            JobRecord job = session.execution().find(runId);
            openPath(job.runDirectory());
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "OpenTools", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void openSelectedLog() {
        Map<String, Object> result = selectedId == null ? null : stepResults.get(selectedId);
        String runId = result == null ? "" : String.valueOf(result.getOrDefault("runId", ""));
        if (runId.isBlank()) {
            return;
        }
        try {
            JobRecord job = session.execution().find(runId);
            Path log = job.runDirectory().resolve("run.log");
            if (!Files.isRegularFile(log)) {
                JOptionPane.showMessageDialog(this,
                        language("workflows.details.no_log", "This run has no log file."),
                        "OpenTools", JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            JTextArea area = new JTextArea(Files.readString(log), 24, 90);
            area.setEditable(false);
            area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
            JOptionPane.showMessageDialog(
                    this,
                    new JScrollPane(area),
                    language("workflows.details.log", "View log") + " · " + selectedId,
                    JOptionPane.PLAIN_MESSAGE
            );
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, rootMessage(ex), "OpenTools", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void retrySelectedStep() {
        String id = selectedId;
        Map<String, Object> result = id == null ? null : stepResults.get(id);
        String runId = result == null ? "" : String.valueOf(result.getOrDefault("runId", ""));
        if (runId.isBlank()) {
            return;
        }
        retryStep.setEnabled(false);
        stepElapsed.setText(language("workflows.details.retrying", "Retrying..."));
        ToolExecutionService execution = session.execution();
        Project project = session.project();
        Thread.ofVirtual().start(() -> {
            try {
                String next = execution.retry(project, runId);
                JobRecord job = awaitJob(execution, next);
                ToolDescriptor descriptor = session.registry().find(job.toolId())
                        .orElseThrow(() -> new IllegalStateException("Tool is no longer registered: " + job.toolId()))
                        .descriptor();
                StepOutput output = new WorkflowRunner(session.registry(), execution, project)
                        .readStepOutput(next, descriptor);
                SwingUtilities.invokeLater(() -> {
                    Map<String, Object> updated = new LinkedHashMap<>(result);
                    updated.put("runId", next);
                    updated.put("status", job.status().name());
                    updated.put("errorCode", job.errorCode());
                    updated.put("errorMessage", job.errorMessage());
                    updated.put("outputs", outputsToMap(output.outputs()));
                    updated.put("metrics", output.metrics());
                    stepResults.put(id, updated);
                    refreshCanvasStatuses();
                    showStepDetails(id);
                    status.setText(language("workflows.details.retry_done",
                            "Step {0} retried: {1}.", id, job.status().name()));
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    stepElapsed.setText(language("workflows.details.retry_failed",
                            "Retry failed: {0}", rootMessage(ex)));
                    retryStep.setEnabled(true);
                });
            }
        });
    }

    private static JobRecord awaitJob(ToolExecutionService execution, String runId) throws Exception {
        JobRecord job = execution.find(runId);
        long deadline = System.nanoTime() + 3_600_000_000_000L;
        while ((job.status() == JobStatus.QUEUED || job.status() == JobStatus.RUNNING)
                && System.nanoTime() < deadline) {
            Thread.sleep(200);
            job = execution.find(runId);
        }
        return job;
    }

    private static String elapsed(JobRecord job) {
        if (job.startedAt() == null) {
            return "—";
        }
        java.time.Instant end = job.finishedAt() == null ? java.time.Instant.now() : job.finishedAt();
        long millis = java.time.Duration.between(job.startedAt(), end).toMillis();
        if (millis < 1000) {
            return millis + " ms";
        }
        return String.format(java.util.Locale.ROOT, "%.1f s", millis / 1000.0);
    }

    private static Map<String, Object> outputsToMap(Map<String, io.opentools.core.workflow.OutputValue> outputs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (Map.Entry<String, io.opentools.core.workflow.OutputValue> entry : outputs.entrySet()) {
            map.put(entry.getKey(), entry.getValue().toMap());
        }
        return map;
    }

    private static int countOutputs(Object outputs) {
        if (!(outputs instanceof Map<?, ?> ports)) {
            return 0;
        }
        int count = 0;
        for (Object value : ports.values()) {
            Map<String, Object> port = stringMap(value);
            Object artifacts = port.get("artifacts");
            if (artifacts instanceof List<?> list) {
                count += list.size();
            }
        }
        return count;
    }

    private static Map<String, Object> stringMap(Object value) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return result;
    }

    private String language(String key, String fallback, Object... arguments) {
        return session.language().text(key, fallback, arguments);
    }

    private static String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }

    private void openPath(Path path) {
        if (path == null) {
            return;
        }
        try {
            if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                JOptionPane.showMessageDialog(this, path.toString(), "OpenTools", JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            Desktop.getDesktop().open(path.toFile());
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, rootMessage(ex),
                    session.language().text("dialog.cannot_open", "Cannot open"),
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private static long number(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static io.opentools.core.workflow.WorkflowSpec coreSpec(WorkflowSpec spec) {
        List<io.opentools.core.workflow.WorkflowStep> steps = new ArrayList<>();
        for (Step step : spec.steps()) {
            steps.add(new io.opentools.core.workflow.WorkflowStep(
                    step.id(), step.toolId(), step.parameters(), step.dependsOn(),
                    step.retry(), step.timeoutSeconds(), step.continueOnError(), step.when()));
        }
        return new io.opentools.core.workflow.WorkflowSpec(
                spec.name(), spec.continueOnError(), steps);
    }

    private static Map<String, Object> resolveProjectPaths(
            ToolDescriptor descriptor,
            Map<String, Object> parameters,
            Project project
    ) {
        Map<String, Object> resolved = new LinkedHashMap<>(parameters);
        for (ToolParameter parameter : descriptor.parameters()) {
            Object value = resolved.get(parameter.id());
            if (parameter.type() == ParameterType.FILES && value instanceof List<?> list) {
                List<String> paths = new ArrayList<>();
                for (Object item : list) {
                    if (!(item instanceof String text) || text.isBlank()) {
                        continue;
                    }
                    Path path = Path.of(text);
                    paths.add(path.isAbsolute()
                            ? path.toString()
                            : project.root().resolve(path).normalize().toString());
                }
                resolved.put(parameter.id(), paths);
                continue;
            }
            if (parameter.type() != ParameterType.FILE && parameter.type() != ParameterType.OUTPUT_FILE) {
                continue;
            }
            if (!(value instanceof String text) || text.isBlank()) {
                continue;
            }
            Path path = Path.of(text);
            if (!path.isAbsolute()) {
                resolved.put(parameter.id(), project.root().resolve(path).normalize().toString());
            }
        }
        return resolved;
    }

    private void log(String message) {
        log.append(message);
        log.append("\n");
        log.setCaretPosition(log.getDocument().getLength());
    }

    static WorkflowSpec parse(String text) throws Exception {
        WorkflowSpec spec = JSON.readValue(text, WorkflowSpec.class);
        if (spec.steps().isEmpty()) {
            throw new IllegalArgumentException("Workflow needs at least one step.");
        }
        return spec;
    }

    static List<String> topologicalOrder(WorkflowSpec spec) {
        try {
            return WorkflowRunner.order(coreSpec(spec));
        } catch (io.opentools.core.workflow.WorkflowException ex) {
            throw new IllegalArgumentException(ex.getMessage(), ex);
        }
    }
    public record WorkflowSpec(String name, boolean continueOnError, List<Step> steps) {
        public WorkflowSpec {
            name = name == null || name.isBlank() ? "workflow" : name;
            steps = steps == null ? List.of() : List.copyOf(steps);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    public record Step(
            String id,
            String toolId,
            Map<String, Object> parameters,
            List<String> dependsOn,
            int retry,
            Integer timeoutSeconds,
            Boolean continueOnError,
            Map<String, Object> when
    ) {
        public Step(String id, String toolId, Map<String, Object> parameters, List<String> dependsOn) {
            this(id, toolId, parameters, dependsOn, 0, null, null, null);
        }

        public Step {
            parameters = parameters == null ? Map.of() : Map.copyOf(parameters);
            dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
            retry = Math.max(0, retry);
            timeoutSeconds = timeoutSeconds == null || timeoutSeconds <= 0 ? null : timeoutSeconds;
            when = when == null ? null : Map.copyOf(when);
        }
    }

    static final class WorkflowCanvas extends JPanel {
        record Connection(String sourceId, String targetId) {
        }

        private WorkflowSpec spec;
        private String error;
        private Map<String, String> statuses = Map.of();
        private Map<String, String> meta = Map.of();
        private Map<String, String> problems = Map.of();
        private Map<String, Map<String, String>> incoming = new LinkedHashMap<>();
        private final Map<String, Point> positions = new LinkedHashMap<>();
        private String selectedId;
        private Consumer<String> selectionListener = ignored -> { };
        private Runnable layoutListener = () -> { };
        private String dragging;
        private Point dragOffset;
        private String connectingFrom;
        private Point connectPoint;
        private Map<String, List<OutputPort>> ports = Map.of();
        private Consumer<Connection> connectionListener = connection -> { };
        private double zoom = 1.0;
        private boolean interactionEnabled = true;
        private boolean panning;
        private Point panStart;
        private Point viewStart;

        WorkflowCanvas() {
            addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent event) {
                    if (!interactionEnabled) {
                        return;
                    }
                    if (SwingUtilities.isMiddleMouseButton(event)) {
                        JViewport viewport = viewport();
                        if (viewport != null) {
                            panning = true;
                            panStart = event.getPoint();
                            viewStart = viewport.getViewPosition();
                        }
                        return;
                    }
                    Point model = modelPoint(event.getPoint());
                    String handle = handleAt(model);
                    if (handle != null) {
                        connectingFrom = handle;
                        connectPoint = model;
                        select(handle);
                        dragging = null;
                        repaint();
                        return;
                    }
                    String id = nodeAt(model);
                    select(id);
                    dragging = id;
                    if (id != null) {
                        Point point = positions.get(id);
                        dragOffset = new Point(model.x - point.x, model.y - point.y);
                    }
                }

                @Override public void mouseReleased(MouseEvent event) {
                    if (!interactionEnabled) {
                        panning = false;
                        dragging = null;
                        dragOffset = null;
                        connectingFrom = null;
                        connectPoint = null;
                        return;
                    }
                    if (panning) {
                        panning = false;
                        panStart = null;
                        viewStart = null;
                        return;
                    }
                    if (connectingFrom != null) {
                        Point model = modelPoint(event.getPoint());
                        String target = nodeAt(model);
                        String source = connectingFrom;
                        connectingFrom = null;
                        connectPoint = null;
                        repaint();
                        if (target != null && !target.equals(source)) {
                            connectionListener.accept(new Connection(source, target));
                        }
                        return;
                    }
                    if (dragging != null) {
                        dragging = null;
                        dragOffset = null;
                        layoutListener.run();
                    }
                }
            });
            addMouseMotionListener(new MouseAdapter() {
                @Override public void mouseDragged(MouseEvent event) {
                    if (!interactionEnabled) {
                        return;
                    }
                    if (panning && panStart != null && viewStart != null) {
                        JViewport viewport = viewport();
                        if (viewport == null) return;
                        int dx = event.getX() - panStart.x;
                        int dy = event.getY() - panStart.y;
                        viewport.setViewPosition(new Point(
                                Math.max(0, viewStart.x - dx),
                                Math.max(0, viewStart.y - dy)));
                        return;
                    }
                    if (connectingFrom != null) {
                        connectPoint = modelPoint(event.getPoint());
                        repaint();
                        return;
                    }
                    if (dragging == null || dragOffset == null) return;
                    Point model = modelPoint(event.getPoint());
                    positions.put(dragging, new Point(
                            Math.max(0, model.x - dragOffset.x),
                            Math.max(0, model.y - dragOffset.y)));
                    revalidate();
                    repaint();
                }
            });
            addMouseWheelListener(event -> {
                if (interactionEnabled && event.isControlDown()) {
                    if (event.getWheelRotation() < 0) {
                        zoomIn();
                    } else {
                        zoomOut();
                    }
                    event.consume();
                }
            });
        }

        void setInteractionEnabled(boolean enabled) {
            interactionEnabled = enabled;
            if (!enabled) {
                panning = false;
                dragging = null;
                dragOffset = null;
                connectingFrom = null;
                connectPoint = null;
            }
            setCursor(java.awt.Cursor.getPredefinedCursor(
                    enabled ? java.awt.Cursor.DEFAULT_CURSOR : java.awt.Cursor.WAIT_CURSOR));
        }

        private JViewport viewport() {
            return getParent() instanceof JViewport viewport ? viewport : null;
        }

        private Point modelPoint(Point point) {
            return new Point(
                    (int) Math.round(point.x / zoom),
                    (int) Math.round(point.y / zoom));
        }

        void setSelectionListener(Consumer<String> listener) {
            selectionListener = listener == null ? ignored -> { } : listener;
        }

        void setLayoutListener(Runnable listener) {
            layoutListener = listener == null ? () -> { } : listener;
        }

        void setPorts(Map<String, List<OutputPort>> ports) {
            this.ports = ports == null ? Map.of() : Map.copyOf(ports);
            repaint();
        }

        void setConnectionListener(Consumer<Connection> listener) {
            connectionListener = listener == null ? connection -> { } : listener;
        }

        private String handleAt(Point model) {
            if (spec == null) {
                return null;
            }
            for (Step step : spec.steps()) {
                if (ports.getOrDefault(step.id(), List.of()).isEmpty()) {
                    continue;
                }
                Point point = positions.get(step.id());
                if (point == null) {
                    continue;
                }
                double dx = model.x - (point.x + 160);
                double dy = model.y - (point.y + 28);
                if (Math.hypot(dx, dy) <= 10) {
                    return step.id();
                }
            }
            return null;
        }

        Map<String, Point> positions() {
            return new LinkedHashMap<>(positions);
        }

        void setPositions(Map<String, Point> values) {
            if (values == null) {
                return;
            }
            positions.putAll(values);
            layoutNodes();
            revalidate();
            repaint();
        }

        void clearPositions() {
            positions.clear();
            if (spec != null) {
                layoutNodes();
            }
            revalidate();
            repaint();
        }

        double zoom() {
            return zoom;
        }

        void setZoom(double value) {
            zoom = Math.max(0.4, Math.min(2.5, value));
            revalidate();
            repaint();
            layoutListener.run();
        }

        void zoomIn() {
            setZoom(zoom * 1.15);
        }

        void zoomOut() {
            setZoom(zoom / 1.15);
        }

        void resetZoom() {
            setZoom(1.0);
        }

        void select(String id) {
            selectedId = id;
            selectionListener.accept(id);
            repaint();
        }

        String selectedId() { return selectedId; }

        void setSpec(WorkflowSpec spec) {
            this.spec = spec;
            this.error = null;
            this.statuses = Map.of();
            this.meta = Map.of();
            buildEdges();
            positions.keySet().removeIf(id -> spec.steps().stream().noneMatch(step -> step.id().equals(id)));
            if (selectedId != null && spec.steps().stream().noneMatch(step -> step.id().equals(selectedId))) {
                selectedId = null;
                selectionListener.accept(null);
            }
            layoutNodes();
            revalidate();
            repaint();
        }

        private void layoutNodes() {
            if (spec == null) return;
            Map<String, Integer> depth = depths(spec);
            Map<Integer, Integer> row = new LinkedHashMap<>();
            for (Step step : spec.steps()) {
                if (positions.containsKey(step.id())) continue;
                int d = depth.getOrDefault(step.id(), 0);
                int r = row.merge(d, 1, Integer::sum) - 1;
                positions.put(step.id(), new Point(30 + d * 220, 30 + r * 90));
            }
        }

        private String nodeAt(Point point) {
            if (spec == null) return null;
            for (Step step : spec.steps()) {
                Point position = positions.get(step.id());
                if (position != null && point.x >= position.x && point.x <= position.x + 160
                        && point.y >= position.y && point.y <= position.y + 56) {
                    return step.id();
                }
            }
            return null;
        }

        void setError(String error) {
            this.spec = null;
            this.error = error;
            this.selectedId = null;
            this.positions.clear();
            this.incoming.clear();
            this.problems = Map.of();
            this.meta = Map.of();
            selectionListener.accept(null);
            repaint();
        }

        private void buildEdges() {
            incoming.clear();
            if (spec == null) {
                return;
            }
            for (Step step : spec.steps()) {
                Map<String, String> sources = new LinkedHashMap<>();
                for (String dependency : step.dependsOn()) {
                    sources.put(dependency, "");
                }
                collectReferences(step.parameters(), sources);
                incoming.put(step.id(), sources);
            }
        }

        private static void collectReferences(Object value, Map<String, String> sources) {
            if (value instanceof Map<?, ?> map) {
                if (map.containsKey("$output")) {
                    String[] parts = referenceParts(String.valueOf(map.get("$output")));
                    if (parts != null) {
                        sources.put(parts[0], parts[1]);
                    }
                    return;
                }
                if (map.containsKey("$metric")) {
                    String[] parts = referenceParts(String.valueOf(map.get("$metric")));
                    if (parts != null) {
                        sources.put(parts[0], "metric " + parts[1]);
                    }
                    return;
                }
                if (map.containsKey("$runId")) {
                    sources.put(String.valueOf(map.get("$runId")), "runId");
                    return;
                }
                for (Object nested : map.values()) {
                    collectReferences(nested, sources);
                }
                return;
            }
            if (value instanceof List<?> list) {
                for (Object nested : list) {
                    collectReferences(nested, sources);
                }
            }
        }

        private static String[] referenceParts(String value) {
            int dot = value == null ? -1 : value.indexOf('.');
            if (dot <= 0 || dot == value.length() - 1) {
                return null;
            }
            return new String[]{value.substring(0, dot), value.substring(dot + 1)};
        }

        void setStatuses(Map<String, String> statuses) {
            this.statuses = statuses == null ? Map.of() : Map.copyOf(statuses);
            repaint();
        }

        void setMeta(Map<String, String> meta) {
            this.meta = meta == null ? Map.of() : Map.copyOf(meta);
            repaint();
        }

        void setStepProgress(String id, double fraction, String message) {
            Map<String, String> next = new LinkedHashMap<>(meta);
            String text = message == null || message.isBlank() ? "RUNNING" : message;
            if (fraction > 0) {
                text = Math.round(fraction * 100) + "% · " + text;
            }
            next.put(id, text);
            meta = Map.copyOf(next);
            repaint();
        }

        void setProblems(Map<String, String> problems) {
            this.problems = problems == null ? Map.of() : Map.copyOf(problems);
            repaint();
        }

        @Override
        public Dimension getPreferredSize() {
            if (spec == null) return new Dimension(600, 260);
            int width = 600;
            int height = 260;
            for (Point point : positions.values()) {
                width = Math.max(width, (int) Math.ceil((point.x + 200) * zoom));
                height = Math.max(height, (int) Math.ceil((point.y + 100) * zoom));
            }
            return new Dimension(width, height);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(getBackground());
                g.fillRect(0, 0, getWidth(), getHeight());
                if (error != null) {
                    g.setColor(new java.awt.Color(150, 60, 60));
                    g.drawString("Invalid workflow: " + error, 18, 30);
                    return;
                }
                if (spec == null) return;
                g.scale(zoom, zoom);
                Map<String, java.awt.Point> points = positions;
                for (Step step : spec.steps()) {
                    java.awt.Point target = points.get(step.id());
                    Map<String, String> sources = incoming.getOrDefault(step.id(), Map.of());
                    for (Map.Entry<String, String> edge : sources.entrySet()) {
                        java.awt.Point source = points.get(edge.getKey());
                        if (source == null || target == null) continue;
                        boolean data = edge.getValue() != null && !edge.getValue().isBlank();
                        g.setColor(data
                                ? new java.awt.Color(45, 110, 180)
                                : new java.awt.Color(150, 160, 170));
                        g.setStroke(data
                                ? new java.awt.BasicStroke(2.0f)
                                : new java.awt.BasicStroke(
                                        1.2f,
                                        java.awt.BasicStroke.CAP_BUTT,
                                        java.awt.BasicStroke.JOIN_ROUND,
                                        0,
                                        new float[]{5f, 4f},
                                        0));
                        QuadCurve2D curve = new QuadCurve2D.Double(
                                source.x + 160, source.y + 28,
                                (source.x + 160 + target.x) / 2.0, (source.y + target.y) / 2.0 - 24,
                                target.x, target.y + 28);
                        g.draw(curve);
                        if (data) {
                            g.setFont(getFont().deriveFont(Font.PLAIN, 10f));
                            g.setColor(new java.awt.Color(45, 110, 180));
                            g.drawString(edge.getValue(),
                                    (source.x + 160 + target.x) / 2,
                                    (source.y + target.y) / 2 - 10);
                        }
                    }
                }
                if (connectingFrom != null && connectPoint != null) {
                    java.awt.Point source = points.get(connectingFrom);
                    if (source != null) {
                        g.setColor(new java.awt.Color(45, 110, 180));
                        g.setStroke(new java.awt.BasicStroke(
                                2.0f,
                                java.awt.BasicStroke.CAP_BUTT,
                                java.awt.BasicStroke.JOIN_ROUND,
                                0,
                                new float[]{6f, 4f},
                                0));
                        g.drawLine(source.x + 160, source.y + 28, connectPoint.x, connectPoint.y);
                    }
                }
                g.setStroke(new java.awt.BasicStroke(1.4f));
                for (Step step : spec.steps()) {
                    java.awt.Point point = points.get(step.id());
                    String state = statuses.getOrDefault(step.id(), "");
                    g.setColor(switch (state) {
                        case "SUCCEEDED" -> new java.awt.Color(220, 240, 226);
                        case "FAILED" -> new java.awt.Color(250, 224, 224);
                        case "SKIPPED" -> new java.awt.Color(238, 238, 238);
                        default -> new java.awt.Color(232, 241, 247);
                    });
                    g.fillRoundRect(point.x, point.y, 160, 56, 12, 12);
                    boolean selected = step.id().equals(selectedId);
                    boolean invalid = problems.containsKey(step.id());
                    g.setColor(invalid
                            ? new java.awt.Color(190, 55, 55)
                            : selected
                            ? new java.awt.Color(35, 110, 190)
                            : new java.awt.Color(70, 110, 130));
                    g.setStroke(new java.awt.BasicStroke(invalid ? 2.8f : selected ? 2.6f : 1.2f));
                    g.drawRoundRect(point.x, point.y, 160, 56, 12, 12);
                    if (invalid) {
                        g.setColor(new java.awt.Color(190, 55, 55));
                        g.fillOval(point.x + 141, point.y + 6, 15, 15);
                        g.setColor(java.awt.Color.WHITE);
                        g.setFont(getFont().deriveFont(Font.BOLD, 11f));
                        g.drawString("!", point.x + 146, point.y + 18);
                    }
                    g.setStroke(new java.awt.BasicStroke(1.4f));
                    g.setColor(new java.awt.Color(38, 58, 70));
                    g.setFont(getFont().deriveFont(Font.BOLD, 13f));
                    g.drawString(step.id(), point.x + 12, point.y + 22);
                    g.setFont(getFont().deriveFont(Font.PLAIN, 11f));
                    g.drawString(step.toolId(), point.x + 12, point.y + 40);
                    if (!state.isBlank()) {
                        g.drawString(state, point.x + 110, point.y + 40);
                    }
                    String extra = meta.getOrDefault(step.id(), "");
                    if (!extra.isBlank()) {
                        g.setFont(getFont().deriveFont(Font.PLAIN, 10f));
                        g.setColor(new java.awt.Color(96, 102, 108));
                        g.drawString(extra, point.x + 12, point.y + 52);
                    }
                    if (!ports.getOrDefault(step.id(), List.of()).isEmpty()) {
                        g.setColor(new java.awt.Color(45, 110, 180));
                        g.fillOval(point.x + 152, point.y + 21, 14, 14);
                        g.setColor(java.awt.Color.WHITE);
                        g.setFont(getFont().deriveFont(Font.BOLD, 9f));
                        g.drawString(">", point.x + 156, point.y + 32);
                    }
                }
            } finally {
                g.dispose();
            }
        }

        private Map<String, Integer> depths(WorkflowSpec spec) {
            Map<String, Integer> depths = new LinkedHashMap<>();
            for (String id : topologicalOrder(spec)) {
                int depth = 0;
                for (String dependency : incoming.getOrDefault(id, Map.of()).keySet()) {
                    depth = Math.max(depth, depths.getOrDefault(dependency, 0) + 1);
                }
                depths.put(id, depth);
            }
            return depths;
        }
    }
}
