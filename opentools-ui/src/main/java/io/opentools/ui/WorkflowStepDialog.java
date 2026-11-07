package io.opentools.ui;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentools.api.tool.Cardinality;
import io.opentools.api.tool.OutputPort;
import io.opentools.api.tool.ParameterType;
import io.opentools.api.tool.ToolDescriptor;
import io.opentools.api.tool.ToolParameter;
import io.opentools.core.i18n.LanguageManager;
import io.opentools.core.tool.ToolRegistry;
import io.opentools.plugin.host.ToolTextResolver;

import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Tool-aware workflow step editor.
 *
 * <p>The form is generated from the selected tool's descriptor. File parameters
 * can bind an upstream output port without hand-writing a JSON reference.</p>
 */
final class WorkflowStepDialog {
    private static final ObjectMapper JSON = new ObjectMapper();

    private final WorkflowPanel.WorkflowSpec spec;
    private final WorkflowPanel.Step initial;
    private final ToolRegistry registry;
    private final LanguageManager language;
    private final ToolTextResolver toolText;
    private final JTextField idField = new JTextField();
    private final JTextField filterField = new JTextField();
    private final JComboBox<ToolDescriptor> toolCombo = new JComboBox<>();
    private final JTextField dependsField = new JTextField();
    private final JSpinner retrySpinner;
    private final JTextField timeoutField = new JTextField();
    private final JComboBox<String> continueCombo = new JComboBox<>(
            new String[]{"Inherit", "Continue", "Stop"});
    private final JTextField whenField = new JTextField();
    private final JPanel fieldsPanel = new JPanel(new GridBagLayout());
    private final Map<String, Object> values = new LinkedHashMap<>();
    private final List<Binding> bindings = new ArrayList<>();
    private ToolDescriptor tool;
    private boolean changingTool;
    private int row;

    private WorkflowStepDialog(
            WorkflowPanel.WorkflowSpec spec,
            WorkflowPanel.Step initial,
            ToolRegistry registry,
            LanguageManager language,
            ToolTextResolver toolText
    ) {
        this.spec = spec;
        this.initial = initial;
        this.registry = registry;
        this.language = language;
        this.toolText = toolText;
        this.values.putAll(initial.parameters());
        this.retrySpinner = new JSpinner(new SpinnerNumberModel(initial.retry(), 0, 10, 1));
        this.timeoutField.setText(initial.timeoutSeconds() == null
                ? ""
                : String.valueOf(initial.timeoutSeconds()));
        this.continueCombo.setSelectedIndex(initial.continueOnError() == null
                ? 0
                : initial.continueOnError() ? 1 : 2);
        try {
            this.whenField.setText(initial.when() == null ? "" : JSON.writeValueAsString(initial.when()));
        } catch (Exception ignored) {
            this.whenField.setText("");
        }
    }

    static WorkflowPanel.Step show(
            Component parent,
            WorkflowPanel.WorkflowSpec spec,
            WorkflowPanel.Step initial,
            ToolRegistry registry,
            LanguageManager language,
            ToolTextResolver toolText
    ) {
        return new WorkflowStepDialog(spec, initial, registry, language, toolText).open(parent);
    }

    private WorkflowPanel.Step open(Component parent) {
        JDialog dialog = new JDialog(
                SwingUtilities.getWindowAncestor(parent),
                language.text("workflows.step.dialog", "Workflow step"),
                Dialog.ModalityType.APPLICATION_MODAL
        );
        dialog.setLayout(new BorderLayout(0, 8));

        JPanel form = new JPanel(new BorderLayout(0, 8));
        form.setBorder(BorderFactory.createEmptyBorder(12, 12, 8, 12));
        form.add(headerPanel(), BorderLayout.NORTH);
        JScrollPane fieldsScroll = new JScrollPane(fieldsPanel);
        fieldsScroll.setBorder(BorderFactory.createLineBorder(new java.awt.Color(218, 222, 225)));
        form.add(fieldsScroll, BorderLayout.CENTER);
        form.add(policyPanel(), BorderLayout.SOUTH);

        JPanel buttons = new JPanel(new BorderLayout(8, 0));
        buttons.setBorder(BorderFactory.createEmptyBorder(0, 12, 12, 12));
        JButton json = new JButton(language.text("workflows.step.edit_json", "Parameters JSON..."));
        json.addActionListener(ignored -> editJson(dialog));
        JPanel rightButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        JButton cancel = new JButton(language.text("workflows.step.cancel", "Cancel"));
        JButton ok = new JButton(language.text("workflows.step.ok", "OK"));
        rightButtons.add(cancel);
        rightButtons.add(ok);
        buttons.add(json, BorderLayout.WEST);
        buttons.add(rightButtons, BorderLayout.EAST);

        dialog.add(form, BorderLayout.CENTER);
        dialog.add(buttons, BorderLayout.SOUTH);
        dialog.getRootPane().setDefaultButton(ok);
        dialog.setSize(new Dimension(780, 680));
        dialog.setLocationRelativeTo(parent);

        WorkflowPanel.Step[] result = new WorkflowPanel.Step[1];
        ok.addActionListener(ignored -> {
            try {
                readValues();
                String stepId = idField.getText().trim();
                validateStepId(stepId);
                ToolDescriptor selected = (ToolDescriptor) toolCombo.getSelectedItem();
                if (selected == null) {
                    throw new IllegalArgumentException(language.text(
                            "workflows.step.tool_required", "Choose a tool."));
                }
                List<String> dependencies = dependencies(dependsField.getText());
                if (dependencies.contains(stepId)) {
                    throw new IllegalArgumentException(language.text(
                            "workflows.step.self_dependency", "A step cannot depend on itself."));
                }
                result[0] = new WorkflowPanel.Step(
                        stepId,
                        selected.id(),
                        new LinkedHashMap<>(values),
                        dependencies,
                        (Integer) retrySpinner.getValue(),
                        timeoutSeconds(),
                        continueOnError(),
                        when()
                );
                dialog.dispose();
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(
                        dialog,
                        ex.getMessage(),
                        language.text("workflows.step.error", "Step error"),
                        JOptionPane.ERROR_MESSAGE
                );
            }
        });
        cancel.addActionListener(ignored -> dialog.dispose());

        idField.setText(initial.id());
        dependsField.setText(String.join(",", initial.dependsOn()));
        rebuildTools("");
        dialog.setVisible(true);
        return result[0];
    }

    private JPanel policyPanel() {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createTitledBorder(
                language.text("workflows.step.policy", "Execution policy")));
        GridBagConstraints labels = new GridBagConstraints();
        labels.gridx = 0;
        labels.anchor = GridBagConstraints.WEST;
        labels.insets = new Insets(3, 0, 3, 8);
        GridBagConstraints fields = new GridBagConstraints();
        fields.gridx = 1;
        fields.weightx = 1;
        fields.fill = GridBagConstraints.HORIZONTAL;
        fields.insets = new Insets(3, 0, 3, 0);

        labels.gridy = 0;
        fields.gridy = 0;
        panel.add(new JLabel(language.text("workflows.step.retry", "Retries")), labels);
        panel.add(retrySpinner, fields);
        labels.gridy = 1;
        fields.gridy = 1;
        panel.add(new JLabel(language.text("workflows.step.timeout", "Timeout (seconds)")), labels);
        panel.add(timeoutField, fields);
        labels.gridy = 2;
        fields.gridy = 2;
        panel.add(new JLabel(language.text("workflows.step.continue", "On failure")), labels);
        panel.add(continueCombo, fields);
        labels.gridy = 3;
        fields.gridy = 3;
        panel.add(new JLabel(language.text("workflows.step.when", "Condition JSON")), labels);
        panel.add(whenField, fields);
        timeoutField.setToolTipText(language.text(
                "workflows.step.timeout_hint", "Blank uses the one-hour default."));
        whenField.setToolTipText(language.text(
                "workflows.step.when_hint",
                "Example: {\"$metric\":\"stats.sequences\",\"gt\":0}"));
        return panel;
    }

    private Integer timeoutSeconds() {
        String text = timeoutField.getText().trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            int seconds = Integer.parseInt(text);
            if (seconds <= 0) {
                throw new NumberFormatException();
            }
            return seconds;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(language.text(
                    "workflows.step.timeout_invalid", "Timeout must be a positive number of seconds."));
        }
    }

    private Boolean continueOnError() {
        int index = continueCombo.getSelectedIndex();
        return index == 0 ? null : index == 1;
    }

    private Map<String, Object> when() {
        String text = whenField.getText().trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            Map<String, Object> condition = JSON.readValue(
                    text, new TypeReference<Map<String, Object>>() {
                    });
            return condition.isEmpty() ? null : condition;
        } catch (Exception ex) {
            throw new IllegalArgumentException(language.text(
                    "workflows.step.when_invalid", "Condition must be a JSON object."));
        }
    }

    private JPanel headerPanel() {
        JPanel header = new JPanel(new GridBagLayout());
        GridBagConstraints labels = new GridBagConstraints();
        labels.gridx = 0;
        labels.anchor = GridBagConstraints.WEST;
        labels.insets = new Insets(3, 0, 3, 8);
        GridBagConstraints fields = new GridBagConstraints();
        fields.gridx = 1;
        fields.weightx = 1;
        fields.fill = GridBagConstraints.HORIZONTAL;
        fields.insets = new Insets(3, 0, 3, 4);

        addRow(header, labels, fields, 0,
                new JLabel(language.text("workflows.step.id", "Step ID")), idField, null);
        addRow(header, labels, fields, 1,
                new JLabel(language.text("workflows.step.tool", "Tool")), filterField, toolCombo);
        addRow(header, labels, fields, 2,
                new JLabel(language.text("workflows.step.depends", "Depends on")), dependsField, null);

        filterField.putClientProperty("JTextField.placeholderText",
                language.text("workflows.step.filter", "Filter tools"));
        filterField.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { rebuildTools(filterField.getText()); }
            @Override public void removeUpdate(DocumentEvent event) { rebuildTools(filterField.getText()); }
            @Override public void changedUpdate(DocumentEvent event) { rebuildTools(filterField.getText()); }
        });
        toolCombo.setPreferredSize(new Dimension(380, toolCombo.getPreferredSize().height));
        toolCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list,
                    Object value,
                    int index,
                    boolean selected,
                    boolean focused
            ) {
                JLabel label = (JLabel) super.getListCellRendererComponent(
                        list, value, index, selected, focused);
                if (value instanceof ToolDescriptor descriptor) {
                    label.setText(toolText.name(descriptor) + " · " + descriptor.id());
                }
                return label;
            }
        });
        toolCombo.addActionListener(ignored -> {
            if (changingTool) {
                return;
            }
            ToolDescriptor selected = (ToolDescriptor) toolCombo.getSelectedItem();
            if (selected == null || (tool != null && tool.id().equals(selected.id()))) {
                return;
            }
            readValues();
            tool = selected;
            dropUnknownValues();
            rebuildFields();
        });
        return header;
    }

    private void addRow(
            JPanel panel,
            GridBagConstraints labels,
            GridBagConstraints fields,
            int row,
            JLabel label,
            JComponent first,
            JComponent second
    ) {
        labels.gridy = row;
        fields.gridy = row;
        panel.add(label, labels);
        JPanel content = new JPanel(new BorderLayout(4, 0));
        content.add(first, BorderLayout.CENTER);
        if (second != null) {
            content.add(second, BorderLayout.EAST);
        }
        panel.add(content, fields);
    }

    private void rebuildTools(String query) {
        String normalized = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String keep = tool == null ? initial.toolId() : tool.id();
        DefaultComboBoxModel<ToolDescriptor> model = new DefaultComboBoxModel<>();
        for (ToolDescriptor candidate : registry.list()) {
            String haystack = candidate.id() + " " + candidate.name() + " " + candidate.category();
            if (candidate.id().equals(keep)
                    || normalized.isBlank()
                    || haystack.toLowerCase(Locale.ROOT).contains(normalized)) {
                model.addElement(candidate);
            }
        }
        ToolDescriptor selected = null;
        changingTool = true;
        try {
            toolCombo.setModel(model);
            for (int index = 0; index < model.getSize(); index++) {
                ToolDescriptor candidate = model.getElementAt(index);
                if (candidate.id().equals(keep)) {
                    selected = candidate;
                    break;
                }
            }
            if (selected == null && model.getSize() > 0) {
                selected = model.getElementAt(0);
            }
            toolCombo.setSelectedItem(selected);
        } finally {
            changingTool = false;
        }
        if (selected != null && (tool == null || !tool.id().equals(selected.id()))) {
            tool = selected;
            dropUnknownValues();
            rebuildFields();
        }
    }

    private void dropUnknownValues() {
        if (tool == null) {
            return;
        }
        LinkedHashSet<String> known = new LinkedHashSet<>();
        for (ToolParameter parameter : tool.parameters()) {
            known.add(parameter.id());
        }
        values.keySet().removeIf(key -> !known.contains(key));
        for (ToolParameter parameter : tool.parameters()) {
            if (!values.containsKey(parameter.id()) && parameter.defaultValue() != null) {
                values.put(parameter.id(), parameter.defaultValue());
            }
        }
    }

    private void rebuildFields() {
        fieldsPanel.removeAll();
        bindings.clear();
        row = 0;
        if (tool == null) {
            fieldsPanel.revalidate();
            fieldsPanel.repaint();
            return;
        }
        for (ToolParameter parameter : tool.parameters()) {
            addParameter(parameter);
        }
        fieldsPanel.revalidate();
        fieldsPanel.repaint();
    }

    private void addParameter(ToolParameter parameter) {
        JLabel label = new JLabel(
                toolText.parameterTitle(tool, parameter) + (parameter.required() ? " *" : ""));
        label.setToolTipText(toolText.parameterDescription(tool, parameter));
        Object value = values.get(parameter.id());
        boolean reference = isReference(value);
        JComponent input;
        Reader reader;
        if (reference) {
            JTextField summary = new JTextField(referenceSummary(value));
            summary.setEditable(false);
            summary.setToolTipText(parameter.description());
            input = summary;
            reader = () -> value;
        } else {
            switch (parameter.type()) {
                case BOOLEAN -> {
                    JCheckBox check = new JCheckBox();
                    check.setSelected(Boolean.TRUE.equals(value));
                    input = check;
                    reader = check::isSelected;
                }
                case ENUM -> {
                    JComboBox<String> combo = new JComboBox<>(parameter.options().toArray(String[]::new));
                    if (value != null) {
                        combo.setSelectedItem(String.valueOf(value));
                    }
                    input = combo;
                    reader = () -> combo.getSelectedItem();
                }
                case INTEGER -> {
                    int min = parameter.min() == null ? Integer.MIN_VALUE : parameter.min().intValue();
                    int max = parameter.max() == null ? Integer.MAX_VALUE : parameter.max().intValue();
                    int current = value instanceof Number number ? number.intValue() : min;
                    JSpinner spinner = new JSpinner(new SpinnerNumberModel(current, min, max, 1));
                    input = spinner;
                    reader = () -> ((Number) spinner.getValue()).intValue();
                }
                case DECIMAL -> {
                    JTextField field = new JTextField(value == null ? "" : String.valueOf(value));
                    input = field;
                    reader = () -> {
                        String text = field.getText().trim();
                        return text.isBlank() ? null : Double.valueOf(text);
                    };
                }
                case TEXT -> {
                    JTextArea area = new JTextArea(value == null ? "" : String.valueOf(value), 3, 36);
                    area.setLineWrap(true);
                    area.setWrapStyleWord(true);
                    input = new JScrollPane(area);
                    reader = () -> {
                        String text = area.getText().strip();
                        return text.isBlank() ? null : text;
                    };
                }
                default -> {
                    JTextField field = new JTextField(value == null ? "" : String.valueOf(value));
                    input = field;
                    reader = () -> {
                        String text = field.getText().trim();
                        return text.isBlank() ? null : text;
                    };
                }
            }
        }

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        if (canBind(parameter.type())) {
            JButton output = new JButton(language.text("workflows.step.use_output", "Use output..."));
            output.addActionListener(ignored -> {
                readValues();
                Map<String, Object> ref = chooseOutput(parameter);
                if (ref != null) {
                    values.put(parameter.id(), ref);
                    rebuildFields();
                }
            });
            buttons.add(output);
        }
        if (reference) {
            JButton clear = new JButton(language.text("workflows.step.clear_reference", "Clear"));
            clear.addActionListener(ignored -> {
                values.remove(parameter.id());
                if (parameter.defaultValue() != null) {
                    values.put(parameter.id(), parameter.defaultValue());
                }
                rebuildFields();
            });
            buttons.add(clear);
        }

        GridBagConstraints labels = new GridBagConstraints();
        labels.gridx = 0;
        labels.gridy = row;
        labels.anchor = GridBagConstraints.NORTHWEST;
        labels.insets = new Insets(4, 0, 4, 8);
        GridBagConstraints fields = new GridBagConstraints();
        fields.gridx = 1;
        fields.gridy = row;
        fields.weightx = 1;
        fields.fill = GridBagConstraints.HORIZONTAL;
        fields.insets = new Insets(4, 0, 4, 0);
        fieldsPanel.add(label, labels);
        JPanel content = new JPanel(new BorderLayout(0, 3));
        content.add(input, BorderLayout.CENTER);
        if (buttons.getComponentCount() > 0) {
            content.add(buttons, BorderLayout.SOUTH);
        }
        fieldsPanel.add(content, fields);
        bindings.add(new Binding(parameter, reader));
        row++;
    }

    private void readValues() {
        if (tool == null) {
            return;
        }
        for (Binding binding : bindings) {
            Object current = values.get(binding.parameter.id());
            if (isReference(current)) {
                continue;
            }
            Object value = binding.reader.read();
            if (value == null || (value instanceof String text && text.isBlank())) {
                values.remove(binding.parameter.id());
            } else {
                values.put(binding.parameter.id(), value);
            }
        }
    }

    private void validateStepId(String stepId) {
        if (stepId.isBlank()) {
            throw new IllegalArgumentException(language.text(
                    "workflows.step.id_required", "Step ID is required."));
        }
        if (!stepId.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException(language.text(
                    "workflows.step.id_invalid",
                    "Step ID may use letters, digits, underscore, or hyphen."));
        }
        for (WorkflowPanel.Step step : spec.steps()) {
            if (!step.id().equals(initial.id()) && step.id().equals(stepId)) {
                throw new IllegalArgumentException(language.text(
                        "workflows.step.id_duplicate", "Duplicate step ID: {0}", stepId));
            }
        }
    }

    private static List<String> dependencies(String text) {
        List<String> dependencies = new ArrayList<>();
        for (String value : text.split(",")) {
            if (!value.isBlank()) {
                dependencies.add(value.trim());
            }
        }
        return dependencies;
    }

    private static boolean canBind(ParameterType type) {
        return switch (type) {
            case FILE, FILES, STRING, TEXT -> true;
            default -> false;
        };
    }

    private static boolean isReference(Object value) {
        if (value instanceof Map<?, ?> map) {
            return map.containsKey("$output") || map.containsKey("$metric") || map.containsKey("$runId");
        }
        if (value instanceof List<?> list) {
            return list.stream().anyMatch(WorkflowStepDialog::isReference);
        }
        return false;
    }

    private static String referenceSummary(Object value) {
        if (value instanceof Map<?, ?> map) {
            if (map.containsKey("$output")) {
                String text = "output: " + map.get("$output");
                if (map.get("index") != null) {
                    text += " [" + map.get("index") + "]";
                }
                return text;
            }
            if (map.containsKey("$metric")) {
                return "metric: " + map.get("$metric");
            }
            if (map.containsKey("$runId")) {
                return "run id: " + map.get("$runId");
            }
        }
        if (value instanceof List<?> list) {
            return list.size() + " workflow reference(s)";
        }
        return String.valueOf(value);
    }

    private Map<String, Object> chooseOutput(ToolParameter parameter) {
        List<WorkflowPanel.Step> upstream = new ArrayList<>();
        for (WorkflowPanel.Step step : spec.steps()) {
            if (!step.id().equals(initial.id())) {
                upstream.add(step);
            }
        }
        if (upstream.isEmpty()) {
            JOptionPane.showMessageDialog(
                    fieldsPanel,
                    language.text("workflows.step.no_upstream", "No other steps are available."),
                    "OpenTools",
                    JOptionPane.INFORMATION_MESSAGE
            );
            return null;
        }

        JComboBox<WorkflowPanel.Step> steps = new JComboBox<>(upstream.toArray(WorkflowPanel.Step[]::new));
        steps.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list,
                    Object value,
                    int index,
                    boolean selected,
                    boolean focused
            ) {
                JLabel label = (JLabel) super.getListCellRendererComponent(
                        list, value, index, selected, focused);
                if (value instanceof WorkflowPanel.Step step) {
                    label.setText(step.id() + " · " + step.toolId());
                }
                return label;
            }
        });
        JList<OutputPort> ports = new JList<>();
        ports.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        ports.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list,
                    Object value,
                    int index,
                    boolean selected,
                    boolean focused
            ) {
                JLabel label = (JLabel) super.getListCellRendererComponent(
                        list, value, index, selected, focused);
                if (value instanceof OutputPort port) {
                    label.setText(port.title() + " · " + port.id() + " · " + port.cardinality());
                }
                return label;
            }
        });
        JSpinner index = new JSpinner(new SpinnerNumberModel(0, 0, Integer.MAX_VALUE, 1));
        JLabel indexLabel = new JLabel(language.text("workflows.step.index", "Index"));
        JPanel indexPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        indexPanel.add(indexLabel);
        indexPanel.add(index);
        indexPanel.setVisible(false);

        Runnable refreshPorts = () -> {
            WorkflowPanel.Step selected = (WorkflowPanel.Step) steps.getSelectedItem();
            List<OutputPort> portsForStep = new ArrayList<>();
            if (selected != null) {
                registry.find(selected.toolId()).ifPresent(open -> portsForStep.addAll(open.descriptor().outputs()));
            }
            ports.setListData(portsForStep.toArray(OutputPort[]::new));
            if (!portsForStep.isEmpty()) {
                ports.setSelectedIndex(0);
            }
            indexPanel.setVisible(parameter.type() != ParameterType.FILES
                    && !portsForStep.isEmpty()
                    && portsForStep.get(0).cardinality() == Cardinality.MULTIPLE);
        };
        steps.addActionListener(ignored -> refreshPorts.run());
        ports.addListSelectionListener(event -> {
            if (event.getValueIsAdjusting()) {
                return;
            }
            OutputPort port = ports.getSelectedValue();
            indexPanel.setVisible(port != null
                    && parameter.type() != ParameterType.FILES
                    && port.cardinality() == Cardinality.MULTIPLE);
        });
        refreshPorts.run();

        JPanel content = new JPanel(new BorderLayout(0, 6));
        JPanel top = new JPanel(new BorderLayout(4, 0));
        top.add(new JLabel(language.text("workflows.step.upstream", "Upstream step")), BorderLayout.WEST);
        top.add(steps, BorderLayout.CENTER);
        content.add(top, BorderLayout.NORTH);
        content.add(new JScrollPane(ports), BorderLayout.CENTER);
        content.add(indexPanel, BorderLayout.SOUTH);
        content.setPreferredSize(new Dimension(520, 280));

        int choice = JOptionPane.showConfirmDialog(
                fieldsPanel,
                content,
                language.text("workflows.step.use_output", "Use output..."),
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE
        );
        if (choice != JOptionPane.OK_OPTION) {
            return null;
        }
        WorkflowPanel.Step step = (WorkflowPanel.Step) steps.getSelectedItem();
        OutputPort port = ports.getSelectedValue();
        if (step == null || port == null) {
            return null;
        }
        Map<String, Object> reference = new LinkedHashMap<>();
        reference.put("$output", step.id() + "." + port.id());
        if (parameter.type() != ParameterType.FILES
                && port.cardinality() == Cardinality.MULTIPLE) {
            reference.put("index", ((Number) index.getValue()).intValue());
        }
        return reference;
    }

    private void editJson(JDialog dialog) {
        try {
            readValues();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(dialog, ex.getMessage(), "OpenTools", JOptionPane.ERROR_MESSAGE);
            return;
        }
        String json;
        try {
            json = JSON.writerWithDefaultPrettyPrinter().writeValueAsString(values);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(dialog, ex.getMessage(), "OpenTools", JOptionPane.ERROR_MESSAGE);
            return;
        }
        JTextArea area = new JTextArea(json, 18, 50);
        area.setFont(new java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, 12));
        int choice = JOptionPane.showConfirmDialog(
                dialog,
                new JScrollPane(area),
                language.text("workflows.step.parameters", "Parameters JSON"),
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE
        );
        if (choice != JOptionPane.OK_OPTION) {
            return;
        }
        try {
            Map<String, Object> parsed = JSON.readValue(
                    area.getText(),
                    new TypeReference<Map<String, Object>>() {
                    }
            );
            if (parsed == null) {
                throw new IllegalArgumentException("Parameters must be a JSON object.");
            }
            values.clear();
            values.putAll(parsed);
            dropUnknownValues();
            rebuildFields();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(
                    dialog,
                    ex.getMessage(),
                    language.text("workflows.step.error", "Step error"),
                    JOptionPane.ERROR_MESSAGE
            );
        }
    }

    @FunctionalInterface
    private interface Reader {
        Object read();
    }

    private record Binding(ToolParameter parameter, Reader reader) {
    }
}
