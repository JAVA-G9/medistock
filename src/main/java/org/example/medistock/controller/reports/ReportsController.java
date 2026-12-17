package org.example.medistock.controller.reports;

import com.medistock.util.SessionContext;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.control.*;
import javafx.scene.control.cell.PropertyValueFactory;
import org.example.medistock.concurrency.CustomEventQueue;
import org.example.medistock.concurrency.EventConsumer;
import org.example.medistock.concurrency.ExpiryMonitorthread;
import org.example.medistock.concurrency.NotificationWorker;
import org.example.medistock.model.AppEvent;
import org.example.medistock.model.ExpiryRecord;
import org.example.medistock.service.expiry.ExpiryService;
import org.example.medistock.service.reports.ReportsService;

import java.net.URL;
import java.util.*;

/**
 * Controller for Inventory Expiry Reports and Concurrency Analytics.
 * Folder: controller/reports/
 * Owned by Member 4 (Expiry, Notifications & Reports).
 */
public class ReportsController implements Initializable {

    // KPI Labels
    @FXML private Label lblHealthScore;
    @FXML private Label lblTotalBatches;
    @FXML private Label lblTotalUnits;
    @FXML private Label lblAtRiskValue;
    @FXML private Label lblAtRiskBatches;
    @FXML private Label lblQueueLoad;

    // Concurrency Controls
    @FXML private Button btnToggleDaemon;
    @FXML private ProgressBar queueProgressBar;
    @FXML private Label lblQueuePercent;
    @FXML private Label lblEventsProcessed;

    // Risk Table
    @FXML private TableView<RiskRow> riskTableView;
    @FXML private TableColumn<RiskRow, String> colRiskCategory;
    @FXML private TableColumn<RiskRow, Integer> colRiskBatches;
    @FXML private TableColumn<RiskRow, Integer> colRiskUnits;
    @FXML private TableColumn<RiskRow, String> colRiskValue;
    @FXML private TableColumn<RiskRow, String> colRiskAction;

    // Thread Inspection Table
    @FXML private TableView<ThreadRow> threadTableView;
    @FXML private TableColumn<ThreadRow, String> colThreadName;
    @FXML private TableColumn<ThreadRow, String> colThreadType;
    @FXML private TableColumn<ThreadRow, Integer> colThreadPriority;
    @FXML private TableColumn<ThreadRow, String> colThreadState;
    @FXML private TableColumn<ThreadRow, String> colThreadRole;

    private final ReportsService reportsService = ReportsService.getInstance();
    private final ExpiryService expiryService = ExpiryService.getInstance();
    private final CustomEventQueue eventQueue = CustomEventQueue.getInstance();
    private final EventConsumer eventConsumer = EventConsumer.getInstance();
    private final ExpiryMonitorthread expiryMonitor = ExpiryMonitorthread.getInstance();
    private final NotificationWorker notificationWorker = NotificationWorker.getInstance();

    private final ObservableList<RiskRow> riskList = FXCollections.observableArrayList();
    private final ObservableList<ThreadRow> threadList = FXCollections.observableArrayList();

    private String getCurrentPharmacyId() {
        return SessionContext.getCurrentPharmacyId("PHARM-001");
    }

    public static class RiskRow {
        private final String category;
        private final int batches;
        private final int units;
        private final double value;
        private final String action;

        public RiskRow(String category, int batches, int units, double value, String action) {
            this.category = category;
            this.batches = batches;
            this.units = units;
            this.value = value;
            this.action = action;
        }

        public String getCategory() { return category; }
        public int getBatches() { return batches; }
        public int getUnits() { return units; }
        public String getValue() { return String.format("$%.2f", value); }
        public String getAction() { return action; }
    }

    public static class ThreadRow {
        private final String name;
        private final String type;
        private final int priority;
        private final String state;
        private final String role;

        public ThreadRow(String name, String type, int priority, String state, String role) {
            this.name = name;
            this.type = type;
            this.priority = priority;
            this.state = state;
            this.role = role;
        }

        public String getName() { return name; }
        public String getType() { return type; }
        public int getPriority() { return priority; }
        public String getState() { return state; }
        public String getRole() { return role; }
    }

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        setupTables();
        populateThreadTable(); // thread table is fast (no DB needed)
        // Load DB-dependent data off the UI thread to prevent navigation freeze
        refreshReportAsync();
    }

    private void setupTables() {
        // Risk Table
        colRiskCategory.setCellValueFactory(new PropertyValueFactory<>("category"));
        colRiskBatches.setCellValueFactory(new PropertyValueFactory<>("batches"));
        colRiskUnits.setCellValueFactory(new PropertyValueFactory<>("units"));
        colRiskValue.setCellValueFactory(new PropertyValueFactory<>("value"));
        colRiskAction.setCellValueFactory(new PropertyValueFactory<>("action"));
        riskTableView.setItems(riskList);

        // Thread Table
        colThreadName.setCellValueFactory(new PropertyValueFactory<>("name"));
        colThreadType.setCellValueFactory(new PropertyValueFactory<>("type"));
        colThreadPriority.setCellValueFactory(new PropertyValueFactory<>("priority"));
        colThreadState.setCellValueFactory(new PropertyValueFactory<>("state"));
        colThreadRole.setCellValueFactory(new PropertyValueFactory<>("role"));
        threadTableView.setItems(threadList);
    }

    public void refreshReport() {
        String pharmacyId = getCurrentPharmacyId();
        applyReportToUi(
                reportsService.generateReport(pharmacyId),
                buildRiskRows(expiryService.getAllExpiryRecords(pharmacyId))
        );
    }

    /**
     * Runs the DB-heavy report generation on a background thread,
     * then pushes UI updates to the JavaFX thread via Platform.runLater.
     * Prevents UI freeze when navigating to this view.
     */
    public void refreshReportAsync() {
        String pharmacyId = getCurrentPharmacyId();
        Thread worker = new Thread(() -> {
            ReportsService.InventoryHealthReport report = reportsService.generateReport(pharmacyId);
            List<RiskRow> computedRisk = buildRiskRows(expiryService.getAllExpiryRecords(pharmacyId));
            Platform.runLater(() -> applyReportToUi(report, computedRisk));
        }, "ReportsController-LoadAsync");
        worker.setDaemon(true);
        worker.start();
    }

    private void applyReportToUi(ReportsService.InventoryHealthReport report, List<RiskRow> computedRisk) {
        if (lblHealthScore != null) lblHealthScore.setText(String.format("%.1f%%", report.healthScorePercent));
        if (lblTotalBatches != null) lblTotalBatches.setText(String.valueOf(report.totalBatches));
        if (lblTotalUnits != null) lblTotalUnits.setText(String.format("%d total stock units", report.totalUnits));
        if (lblAtRiskValue != null) lblAtRiskValue.setText(String.format("$%.2f", report.atRiskValue));
        if (lblAtRiskBatches != null) {
            int atRiskCount = report.expiredCount + report.criticalCount + report.nearExpiryCount;
            lblAtRiskBatches.setText(String.format("%d batches requiring action", atRiskCount));
        }

        int size = eventQueue.size();
        int capacity = eventQueue.getCapacity();
        double ratio = capacity > 0 ? (double) size / capacity : 0.0;
        if (lblQueueLoad != null) lblQueueLoad.setText(String.format("%d / %d", size, capacity));
        if (queueProgressBar != null) queueProgressBar.setProgress(ratio);
        if (lblQueuePercent != null) lblQueuePercent.setText(String.format("%.1f%% buffer load", ratio * 100));
        if (lblEventsProcessed != null) lblEventsProcessed.setText("Total Events Consumed: " + eventConsumer.getProcessedCount());
        if (btnToggleDaemon != null) {
            btnToggleDaemon.setText(expiryMonitor.isMonitoring() ? "⏸ Pause Daemon" : "▶ Resume Daemon");
        }

        riskList.setAll(computedRisk);
        populateThreadTable();
    }

    private List<RiskRow> buildRiskRows(List<ExpiryRecord> records) {
        Map<ExpiryRecord.ExpiryStatus, int[]> counts = new EnumMap<>(ExpiryRecord.ExpiryStatus.class);
        Map<ExpiryRecord.ExpiryStatus, Double> values = new EnumMap<>(ExpiryRecord.ExpiryStatus.class);
        for (ExpiryRecord.ExpiryStatus s : ExpiryRecord.ExpiryStatus.values()) {
            counts.put(s, new int[2]);
            values.put(s, 0.0);
        }
        for (ExpiryRecord r : records) {
            ExpiryRecord.ExpiryStatus s = r.getStatus();
            if (s != null) {
                counts.get(s)[0]++;
                counts.get(s)[1] += r.getQuantity();
                values.put(s, values.get(s) + r.getTotalValue());
            }
        }
        return List.of(
                riskRow("EXPIRED (Past Date)", ExpiryRecord.ExpiryStatus.EXPIRED, counts, values, "Quarantine immediately; prohibit dispensing; initiate safe disposal"),
                riskRow("CRITICAL (<= 15 Days)", ExpiryRecord.ExpiryStatus.CRITICAL, counts, values, "Urgent surplus listing on marketplace with maximum discount; prioritize dispensing"),
                riskRow("NEAR-EXPIRY (<= 30 Days)", ExpiryRecord.ExpiryStatus.EXPIRING_SOON, counts, values, "Publish to inter-pharmacy exchange; rotate stock to front shelves"),
                riskRow("ATTENTION (<= 60 Days)", ExpiryRecord.ExpiryStatus.ATTENTION, counts, values, "Monitor consumption rate; evaluate upcoming bulk prescription demands"),
                riskRow("SAFE (> 60 Days)", ExpiryRecord.ExpiryStatus.SAFE, counts, values, "Optimal condition; normal standard storage & routine monitoring")
        );
    }

    private RiskRow riskRow(String label, ExpiryRecord.ExpiryStatus status,
                            Map<ExpiryRecord.ExpiryStatus, int[]> counts,
                            Map<ExpiryRecord.ExpiryStatus, Double> values, String action) {
        int[] c = counts.get(status);
        return new RiskRow(label, c[0], c[1], values.get(status), action);
    }

    private void populateThreadTable() {
        List<ThreadRow> list = new ArrayList<>();

        list.add(new ThreadRow(
                "MediStock-ExpiryMonitor-Daemon",
                "Daemon",
                expiryMonitor.getPriority(),
                expiryMonitor.getState().name(),
                "Member 4: Continuous background inventory sweep (Periodic polling every 5000ms)"
        ));

        list.add(new ThreadRow(
                "EventConsumer-Thread",
                "Daemon",
                Thread.NORM_PRIORITY,
                eventConsumer.getThreadState().name(),
                "Member 4: Guarded block wait() consumer on CustomEventQueue for inter-member exchange events"
        ));

        list.add(new ThreadRow(
                "NotificationWorker-Thread",
                "Daemon",
                Thread.NORM_PRIORITY - 1,
                notificationWorker.isRunning() ? "RUNNABLE / WAITING" : "TERMINATED",
                "Member 4: Asynchronous JDBC database persistence of generated alerts without UI lag"
        ));

        list.add(new ThreadRow(
                "EventProducer-Thread",
                "Daemon",
                Thread.NORM_PRIORITY,
                "TIMED_WAITING / RUNNABLE",
                "Member 3: Produces AppEvents when listings or transfers change; notifies CustomEventQueue"
        ));

        list.add(new ThreadRow(
                "JavaFX Application Thread",
                "User (Main)",
                Thread.MAX_PRIORITY,
                "RUNNABLE",
                "All Members: Renders UI, responds to user mouse/keyboard input and dispatches background tasks"
        ));

        threadList.setAll(list);
    }

    @FXML
    private void handleProduceEvent(ActionEvent event) {
        String pharmacyId = getCurrentPharmacyId();
        String sourcePharmacyId = "PHARM-001".equalsIgnoreCase(pharmacyId) ? "PHARM-002" : "PHARM-001";
        String id = "EVT-MANUAL-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        AppEvent evt = new AppEvent(
                id,
                AppEvent.EventType.LISTING_CREATED,
                sourcePharmacyId,
                pharmacyId,
                "LST-SIM-" + System.currentTimeMillis() % 1000,
                "Partner facility published surplus listing: 50 units of Paracetamol (Simulated Producer Event)"
        );

        try {
            eventQueue.put(evt);
            System.out.println("[ReportsController] Produced event to CustomEventQueue: " + id);
            Thread.sleep(80);
            refreshReport();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @FXML
    private void handleConsumeEvent(ActionEvent event) {
        AppEvent taken = eventQueue.poll();
        if (taken != null) {
            System.out.println("[ReportsController] Manually polled event from CustomEventQueue: " + taken.getEventId());
        }
        refreshReport();
    }

    @FXML
    private void handleToggleDaemon(ActionEvent event) {
        if (expiryMonitor.isMonitoring()) {
            expiryMonitor.stopMonitoring();
        } else {
            expiryMonitor.startMonitoring();
        }
        refreshReportAsync();
    }

    @FXML
    private void handleRefresh(ActionEvent event) {
        expiryService.invalidateCache();
        refreshReportAsync();
    }
}
