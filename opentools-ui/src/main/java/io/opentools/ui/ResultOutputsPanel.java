package io.opentools.ui;

import io.opentools.core.i18n.LanguageManager;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/**
 * Tabular list of every output file produced by a job.
 */
final class ResultOutputsPanel extends JPanel {
    /**
     * Actions supplied by the result page.
     *
     * @param open open a file with the system default program
     * @param reveal show a file in its folder
     * @param copyPath copy a path to the clipboard
     */
    record Actions(Consumer<Path> open, Consumer<Path> reveal, Consumer<Path> copyPath) {
    }

    private final LanguageManager language;
    private final Actions actions;
    private final OutputsTableModel model;
    private final JTable table;
    private final JLabel status = new JLabel();

    ResultOutputsPanel(LanguageManager language, Actions actions) {
        this.language = language;
        this.actions = actions;
        this.model = new OutputsTableModel(language);
        this.table = createTable();
        setLayout(new BorderLayout(0, 6));
        setBorder(BorderFactory.createEmptyBorder(2, 0, 0, 0));
        table.setFillsViewportHeight(true);
        table.setRowHeight(24);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getColumnModel().getColumn(0).setPreferredWidth(260);
        table.getColumnModel().getColumn(1).setPreferredWidth(680);
        table.getColumnModel().getColumn(2).setPreferredWidth(90);
        table.getColumnModel().getColumn(2).setMaxWidth(110);
        table.getColumnModel().getColumn(2).setCellRenderer(new OpenCellRenderer());
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                int viewRow = table.rowAtPoint(event.getPoint());
                if (viewRow < 0) {
                    return;
                }
                int viewColumn = table.columnAtPoint(event.getPoint());
                int row = table.convertRowIndexToModel(viewRow);
                if (SwingUtilities.isRightMouseButton(event)) {
                    table.setRowSelectionInterval(viewRow, viewRow);
                    showMenu(event, row);
                    return;
                }
                if (viewColumn == 2 || event.getClickCount() == 2) {
                    openRow(row);
                }
            }
        });
        table.getInputMap(JComponent.WHEN_FOCUSED)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "openOutput");
        table.getActionMap().put("openOutput", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                int viewRow = table.getSelectedRow();
                if (viewRow >= 0) {
                    openRow(table.convertRowIndexToModel(viewRow));
                }
            }
        });
        status.setForeground(new Color(96, 102, 108));
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(status, BorderLayout.SOUTH);
        clear();
    }

    private JTable createTable() {
        return new JTable(model) {
            @Override
            public String getToolTipText(MouseEvent event) {
                int viewRow = rowAtPoint(event.getPoint());
                if (viewRow < 0) {
                    return null;
                }
                ResultOutputs.Row row = model.row(convertRowIndexToModel(viewRow));
                return row.path().isBlank() ? row.title() : row.path();
            }
        };
    }

    void setRows(List<ResultOutputs.Row> rows) {
        List<ResultOutputs.Row> values = rows == null ? List.of() : List.copyOf(rows);
        model.setRows(values);
        status.setText(values.isEmpty()
                ? language.text("results.outputs.none", "This result has no output files.")
                : language.text("results.outputs.count", "{0} output file(s).", values.size()));
    }

    void clear() {
        model.setRows(List.of());
        status.setText(language.text("results.outputs.none", "This result has no output files."));
    }

    private void openRow(int modelRow) {
        ResultOutputs.Row row = model.row(modelRow);
        if (!row.produced() || !row.exists() || row.path().isBlank()) {
            return;
        }
        try {
            actions.open().accept(Path.of(row.path()));
        } catch (RuntimeException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "OpenTools", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void showMenu(MouseEvent event, int modelRow) {
        ResultOutputs.Row row = model.row(modelRow);
        boolean hasPath = !row.path().isBlank();
        boolean exists = row.produced() && row.exists() && hasPath;
        JPopupMenu menu = new JPopupMenu();
        JMenuItem open = new JMenuItem(language.text("results.outputs.open", "Open"));
        open.setEnabled(exists);
        open.addActionListener(ignored -> openRow(modelRow));
        JMenuItem reveal = new JMenuItem(language.text("results.outputs.reveal", "Show in folder"));
        reveal.setEnabled(hasPath);
        reveal.addActionListener(ignored -> withPath(row, actions.reveal()));
        JMenuItem copy = new JMenuItem(language.text("results.outputs.copy_path", "Copy path"));
        copy.setEnabled(hasPath);
        copy.addActionListener(ignored -> withPath(row, actions.copyPath()));
        menu.add(open);
        menu.add(reveal);
        menu.add(copy);
        menu.show(table, event.getX(), event.getY());
    }

    private void withPath(ResultOutputs.Row row, Consumer<Path> action) {
        if (row.path().isBlank()) {
            return;
        }
        try {
            action.accept(Path.of(row.path()));
        } catch (RuntimeException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "OpenTools", JOptionPane.ERROR_MESSAGE);
        }
    }

    private final class OpenCellRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(
                JTable table,
                Object value,
                boolean selected,
                boolean focused,
                int row,
                int column
        ) {
            JLabel label = (JLabel) super.getTableCellRendererComponent(
                    table, value, selected, focused, row, column);
            boolean enabled = value != null && !value.toString().isBlank();
            label.setHorizontalAlignment(SwingConstants.CENTER);
            label.setText(enabled ? language.text("results.outputs.open", "Open") : "");
            if (selected) {
                label.setForeground(table.getSelectionForeground());
            } else {
                label.setForeground(enabled
                        ? new Color(0, 102, 204)
                        : UIManager.getColor("Label.disabledForeground"));
            }
            label.setCursor(enabled
                    ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                    : Cursor.getDefaultCursor());
            return label;
        }
    }

    private static final class OutputsTableModel extends AbstractTableModel {
        private final LanguageManager language;
        private List<ResultOutputs.Row> rows = List.of();

        private OutputsTableModel(LanguageManager language) {
            this.language = language;
        }

        private void setRows(List<ResultOutputs.Row> rows) {
            this.rows = rows == null ? List.of() : List.copyOf(rows);
            fireTableDataChanged();
        }

        private ResultOutputs.Row row(int index) {
            return rows.get(index);
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return 3;
        }

        @Override
        public String getColumnName(int column) {
            return switch (column) {
                case 0 -> language.text("results.outputs.result", "Result");
                case 1 -> language.text("results.outputs.path", "File path");
                case 2 -> language.text("results.outputs.open_column", "Open");
                default -> "";
            };
        }

        @Override
        public Class<?> getColumnClass(int columnIndex) {
            return String.class;
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            ResultOutputs.Row row = rows.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> title(row);
                case 1 -> row.path().isBlank() ? "—" : row.path();
                case 2 -> row.produced() && row.exists() && !row.path().isBlank()
                        ? language.text("results.outputs.open", "Open") : "";
                default -> "";
            };
        }

        private String title(ResultOutputs.Row row) {
            if (!row.produced()) {
                return row.title() + " · " + language.text("results.outputs.missing", "not produced");
            }
            if (!row.exists()) {
                return row.title() + " · " + language.text("results.outputs.deleted", "file missing");
            }
            return row.title();
        }
    }
}
