package org.example.medistock.controller.expiry;

import com.medistock.model.Pharmacy;
import com.medistock.util.SessionContext;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.cell.PropertyValueFactory;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import org.example.medistock.concurrency.ExpiryMonitorthread;
import org.example.medistock.model.ExpiryRecord;
import org.example.medistock.model.MedicineBatch;
import org.example.medistock.service.expiry.ExpiryService;
import org.example.medistock.service.reports.ReportsService;

import java.io.File;
import java.net.URL;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.ResourceBundle;

/**
 * Controller for Medicine Expiry Monitoring view.
 * Folder: controller/expiry/
 * Owned by Member 4 (Expiry, Notifications &amp; Reports).
 * Coordinates batch table display, Stream filtering, CRUD actions, CSV import/export,
 * daemon status tracing, and immediate scans.
 */
public class ExpiryController implements Initializable, ExpiryMonitorthread.ScanListener {

    // Header & Badges
    @FXML private Label lblDaemonStatusPill;

    // KPI Labels
    @FXML private Label lblKpiNearExpiry;
    @FXML private Label lblKpiCritical;
    @FXML private Label lblKpiExpired;
    @FXML private Label lblKpiAtRiskValue;

    // Concurrency Daemon Widget
    @FXML private Label lblThreadState;
    @FXML private Label lblDaemonCycleInfo;
    @FXML private Button btnTriggerScan;
    @FXML private Button btnToggleDaemon;

    // Action Strip
    @FXML private TextField txtSearch;
    @FXML private ComboBox<String> cmbStatusFilter;
    @FXML private Label lblTableCount;

    // TableView & Columns
    @FXML private TableView<ExpiryRecord> expiryTableView;
    @FXML private TableColumn<ExpiryRecord, String> colBatchNumber;
    @FXML private TableColumn<ExpiryRecord, String> colMedicineName;
    @FXML private TableColumn<ExpiryRecord, String> colExpiryDate;
    @FXML private TableColumn<ExpiryRecord, String> colDaysRemaining;
    @FXML private TableColumn<ExpiryRecord, Integer> colQuantity;
    @FXML private TableColumn<ExpiryRecord, Double> colUnitPrice;
    @FXML private TableColumn<ExpiryRecord, String> colTotalValue;
    @FXML private TableColumn<ExpiryRecord, String> colStatus;

    private final ExpiryService expiryService = ExpiryService.getInstance();
    private final ReportsService reportsService = ReportsService.getInstance();
    private final ExpiryMonitorthread monitorThread = ExpiryMonitorthread.getInstance();
    private final ObservableList<ExpiryRecord> recordsList = FXCollections.observableArrayList();

    private String getCurrentPharmacyId() {
        Pharmacy current = SessionContext.getCurrentPharmacy();
        if (current != null && current.getId() != null && !current.getId().isBlank()) {
            return current.getId();
        }
        return "PHARM-001";
    }

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        setupTable();
        setupFilters();

        // 1. Immediately render cached records (0ms instant display - no blank table wait!)
        applyFilters();
        updateKpis();

        // Register controller as listener for background daemon sweeps
        monitorThread.addListener(this);

        // Start daemon thread if not already active
        if (!monitorThread.isMonitoring()) {
            monitorThread.startMonitoring();
        }
        updateDaemonUiStatus();

        // 2. Fetch fresh updates asynchronously in the background
        loadRecordsAsync();
    }

    private void setupTable() {
        colBatchNumber.setCellValueFactory(new PropertyValueFactory<>("batchNumber"));
        colMedicineName.setCellValueFactory(new PropertyValueFactory<>("medicineName"));
        colExpiryDate.setCellValueFactory(new PropertyValueFactory<>("formattedExpiryDate"));
        colDaysRemaining.setCellValueFactory(new PropertyValueFactory<>("daysRemainingDisplay"));
        colQuantity.setCellValueFactory(new PropertyValueFactory<>("quantity"));
        colUnitPrice.setCellValueFactory(new PropertyValueFactory<>("unitPrice"));
        colTotalValue.setCellValueFactory(new PropertyValueFactory<>("formattedTotalValue"));

        // Custom styled pill badge for Status column
        colStatus.setCellValueFactory(new PropertyValueFactory<>("statusDisplayName"));
        colStatus.setCellFactory(column -> new TableCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                    setStyle("");
                } else {
                    ExpiryRecord record = getTableView().getItems().get(getIndex());
                    Label badge = new Label(item);
                    badge.setStyle(record.getStatusBadgeStyle());
                    setGraphic(badge);
                    setText(null);
                }
            }
        });

        expiryTableView.setItems(recordsList);
    }

    private void setupFilters() {
        cmbStatusFilter.getItems().addAll("ALL", "EXPIRED", "CRITICAL", "EXPIRING_SOON", "ATTENTION", "SAFE");
        cmbStatusFilter.setValue("ALL");

        txtSearch.textProperty().addListener((obs, oldVal, newVal) -> applyFilters());
        cmbStatusFilter.valueProperty().addListener((obs, oldVal, newVal) -> applyFilters());
    }

    public void loadRecords() {
        applyFilters();
        updateKpis();
        updateDaemonUiStatus();
    }

    /**
     * Loads records on a background thread so the UI remains responsive.
     * Uses Platform.runLater to push results back to the JavaFX thread.
     */
    public void loadRecordsAsync() {
        runBackground("ExpiryController-LoadAsync", () -> {
            String pharmacyId = getCurrentPharmacyId();
            String query = txtSearch.getText();
            String filter = cmbStatusFilter.getValue();
            List<ExpiryRecord> filtered = expiryService.filterRecords(pharmacyId, query, filter);
            List<ExpiryRecord> all = expiryService.getAllExpiryRecords(pharmacyId);
            long distinctMedicines = countDistinctMedicines(filtered);
            ReportsService.InventoryHealthReport report = reportsService.generateReport(pharmacyId);

            Platform.runLater(() -> {
                recordsList.setAll(filtered);
                updateTableCountLabel(filtered.size(), all.size(), distinctMedicines);
                applyReportToKpis(report);
                updateDaemonUiStatus();
            });
        });
    }

    private void applyFilters() {
        String pharmacyId = getCurrentPharmacyId();
        String query = txtSearch.getText();
        String filter = cmbStatusFilter.getValue();
        List<ExpiryRecord> filtered = expiryService.filterCachedRecords(pharmacyId, query, filter);
        int totalCached = expiryService.getCachedExpiryRecordsOnly(pharmacyId).size();
        long distinctMedicines = countDistinctMedicines(filtered);
        recordsList.setAll(filtered);
        updateTableCountLabel(filtered.size(), totalCached, distinctMedicines);
    }

    private long countDistinctMedicines(List<ExpiryRecord> records) {
        return records.stream()
                .map(ExpiryRecord::getMedicineName)
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(name -> !name.isEmpty())
                .distinct()
                .count();
    }

    private void updateTableCountLabel(int shown, int total, long distinctMedicines) {
        if (lblTableCount != null) {
            lblTableCount.setText(String.format("Showing %d of %d batches (%d medicines)", shown, total, distinctMedicines));
        }
    }

    private void updateKpis() {
        applyReportToKpis(reportsService.generateCachedReport(getCurrentPharmacyId()));
    }

    private void applyReportToKpis(ReportsService.InventoryHealthReport report) {
        if (report == null) return;
        if (lblKpiNearExpiry != null) lblKpiNearExpiry.setText(String.valueOf(report.nearExpiryCount));
        if (lblKpiCritical != null) lblKpiCritical.setText(String.valueOf(report.criticalCount));
        if (lblKpiExpired != null) lblKpiExpired.setText(String.valueOf(report.expiredCount));
        if (lblKpiAtRiskValue != null) lblKpiAtRiskValue.setText(String.format("$%.2f", report.atRiskValue));
    }

    private void updateDaemonUiStatus() {
        boolean isRunning = monitorThread.isMonitoring();
        if (lblDaemonStatusPill != null) {
            lblDaemonStatusPill.setText(isRunning ? "DAEMON ACTIVE" : "DAEMON PAUSED");
            lblDaemonStatusPill.setStyle(isRunning
                    ? "-fx-background-color: #d1fae5; -fx-text-fill: #065f46;"
                    : "-fx-background-color: #fee2e2; -fx-text-fill: #991b1b;");
        }
        if (lblThreadState != null) {
            lblThreadState.setText("State: " + monitorThread.getState().name());
        }
        if (lblDaemonCycleInfo != null) {
            lblDaemonCycleInfo.setText(String.format("Sweep Cycle: #%d | Flagged: %d items | Sweep Interval: %d ms",
                    monitorThread.getScanCycle(), monitorThread.getFlaggedCount(), monitorThread.getIntervalMillis()));
        }
        if (btnToggleDaemon != null) {
            btnToggleDaemon.setText(isRunning ? "⏸ Pause Monitor" : "▶ Resume Monitor");
        }
    }

    @FXML
    private void handleTriggerImmediateScan(ActionEvent event) {
        runBackground("ImmediateScan-Worker", () -> {
            String pharmacyId = getCurrentPharmacyId();
            List<ExpiryRecord> urgent = expiryService.checkAndProcessExpiries(pharmacyId);
            int totalTracked = expiryService.getCachedExpiryRecordsOnly(pharmacyId).size();
            Platform.runLater(() -> {
                loadRecords();
                showAlert(Alert.AlertType.INFORMATION,
                        "Expiry Scan Complete",
                        "Real-Time Batch Verification Finished",
                        String.format("Scan processed %d tracked batches. Flagged %d critical or near-expiry batches.",
                                totalTracked, urgent.size()));
            });
        });
    }

    @FXML
    private void handleToggleDaemon(ActionEvent event) {
        if (monitorThread.isMonitoring()) {
            monitorThread.stopMonitoring();
        } else {
            monitorThread.startMonitoring();
        }
        updateDaemonUiStatus();
    }

    @FXML
    private void handleRefresh(ActionEvent event) {
        if (lblTableCount != null) lblTableCount.setText("Refreshing...");
        expiryService.invalidateCache();
        loadRecordsAsync();
    }

    @FXML
    private void handleUpdateSelectedExpiry(ActionEvent event) {
        ExpiryRecord selected = expiryTableView.getSelectionModel().getSelectedItem();
        if (selected == null) {
            showAlert(Alert.AlertType.WARNING,
                    "No Batch Selected",
                    "Select a Batch Row",
                    "Please select a batch in the table before updating its expiry date.");
            return;
        }

        Dialog<LocalDate> dialog = new Dialog<>();
        dialog.setTitle("Update Batch Expiry Date");
        dialog.setHeaderText("Batch " + selected.getBatchNumber() + " — " + selected.getMedicineName());

        ButtonType saveButtonType = new ButtonType("Save Date", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(saveButtonType, ButtonType.CANCEL);

        DatePicker datePicker = new DatePicker(selected.getExpiryDate() != null ? selected.getExpiryDate() : LocalDate.now());
        datePicker.setEditable(false);
        VBox content = new VBox(8.0, new Label("Select new expiry date:"), datePicker);
        dialog.getDialogPane().setContent(content);
        dialog.setResultConverter(btn -> btn == saveButtonType ? datePicker.getValue() : null);

        dialog.showAndWait().ifPresent(newDate -> runBackground("UpdateBatchExpiry-Worker", () -> {
            try {
                boolean updated = expiryService.updateBatchExpiry(selected.getBatchNumber(), newDate);
                expiryService.invalidateCache();
                Platform.runLater(() -> {
                    loadRecordsAsync();
                    showAlert(updated ? Alert.AlertType.INFORMATION : Alert.AlertType.WARNING,
                            "Update Batch Expiry",
                            updated ? "Expiry Date Updated" : "Batch Not Updated",
                            updated
                                    ? String.format("Batch %s expiry updated to %s.", selected.getBatchNumber(), newDate)
                                    : "Could not locate batch " + selected.getBatchNumber() + " for update.");
                });
            } catch (IllegalArgumentException ex) {
                Platform.runLater(() -> showAlert(Alert.AlertType.ERROR,
                        "Validation Error",
                        "Invalid Expiry Date",
                        ex.getMessage()));
            }
        }));
    }

    @FXML
    private void handleExportCsv(ActionEvent event) {
        String pharmacyId = getCurrentPharmacyId();
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Export Expiry Records to CSV");
        chooser.setInitialFileName("expiry-records-" + pharmacyId + ".csv");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV Files (*.csv)", "*.csv"));

        Window window = expiryTableView.getScene() != null ? expiryTableView.getScene().getWindow() : null;
        File chosen = chooser.showSaveDialog(window);
        if (chosen == null) return;

        runBackground("ExportExpiryCsv-Worker", () -> {
            try {
                int exported = expiryService.exportExpiryRecordsToCsv(pharmacyId, chosen.toPath());
                Platform.runLater(() -> showAlert(Alert.AlertType.INFORMATION,
                        "CSV Export Complete",
                        "Exported Expiry Schedule",
                        String.format("Successfully exported %d expiry records to:%n%s", exported, chosen.getAbsolutePath())));
            } catch (Exception ex) {
                Platform.runLater(() -> showAlert(Alert.AlertType.ERROR,
                        "Export Failed",
                        "Unable to Export CSV",
                        ex.getMessage()));
            }
        });
    }

    @FXML
    private void handleImportCsv(ActionEvent event) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Import Medicine Batches from CSV");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV Files (*.csv)", "*.csv"));

        Window window = expiryTableView.getScene() != null ? expiryTableView.getScene().getWindow() : null;
        File chosen = chooser.showOpenDialog(window);
        if (chosen == null) return;

        runBackground("ImportExpiryCsv-Worker", () -> {
            try {
                ExpiryService.FileOperationResult<MedicineBatch> result = expiryService.importBatchesFromCsv(chosen.toPath());
                expiryService.invalidateCache();
                Platform.runLater(() -> {
                    loadRecordsAsync();
                    StringBuilder msg = new StringBuilder();
                    msg.append(String.format("Imported %d valid batch(es) from %s.", result.getProcessedCount(), chosen.getName()));
                    if (result.hasErrors()) {
                        msg.append(String.format("%n%nSkipped %d invalid row(s):%n", result.getValidationErrors().size()));
                        result.getValidationErrors().stream().limit(5).forEach(err -> msg.append("• ").append(err).append('\n'));
                    }
                    showAlert(result.hasErrors() ? Alert.AlertType.WARNING : Alert.AlertType.INFORMATION,
                            "CSV Import Summary",
                            "Batch Import Finished",
                            msg.toString());
                });
            } catch (Exception ex) {
                Platform.runLater(() -> showAlert(Alert.AlertType.ERROR,
                        "Import Failed",
                        "Unable to Import CSV",
                        ex.getMessage()));
            }
        });
    }

    @FXML
    private void handleDisposeExpired(ActionEvent event) {
        List<ExpiryRecord> expired = recordsList.stream()
                .filter(r -> r.getStatus() == ExpiryRecord.ExpiryStatus.EXPIRED)
                .toList();

        if (expired.isEmpty()) {
            showAlert(Alert.AlertType.INFORMATION,
                    "No Expired Stock",
                    "Inventory Clean",
                    "No expired batches found in the current view.");
            return;
        }

        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.setTitle("Confirm Stock Disposal");
        confirm.setHeaderText("Quarantine and Dispose Expired Stock");
        confirm.setContentText(String.format("Are you sure you want to quarantine and dispose %d expired batches?", expired.size()));
        confirm.showAndWait().ifPresent(response -> {
            if (response == ButtonType.OK) {
                runBackground("DisposeExpired-Worker", () -> {
                    expired.stream()
                            .map(ExpiryRecord::getBatchNumber)
                            .forEach(expiryService::disposeBatch);
                    expiryService.invalidateCache();
                    Platform.runLater(this::loadRecordsAsync);
                });
            }
        });
    }

    private void runBackground(String threadName, Runnable task) {
        Thread worker = new Thread(task, threadName);
        worker.setDaemon(true);
        worker.start();
    }

    private void showAlert(Alert.AlertType type, String title, String header, String content) {
        Alert alert = new Alert(type);
        alert.setTitle(title);
        alert.setHeaderText(header);
        alert.setContentText(content);
        alert.showAndWait();
    }

    @Override
    public void onScanCompleted(int cycle, List<ExpiryRecord> atRiskRecords) {
        // Daemon sweep refreshed dbCache on background thread; refresh table, KPIs & daemon widgets on FX thread
        Platform.runLater(this::loadRecords);
    }
}
