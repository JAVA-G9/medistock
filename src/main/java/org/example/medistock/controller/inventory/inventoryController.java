
package org.example.medistock.controller.inventory;

import com.medistock.util.SessionContext;
import org.example.medistock.service.expiry.ExpiryService;
import org.example.medistock.util.DBConnection;
import org.example.medistock.util.InventoryCsvHandler;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.scene.control.*;
import javafx.scene.control.cell.PropertyValueFactory;
import javafx.stage.FileChooser;

import java.io.File;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class inventoryController {

    private static final int LOW_STOCK_THRESHOLD = 20;
    private static final int NEAR_EXPIRY_DAYS = 30;

    // KPI LABELS

    @FXML private Label expiredBatchesLabel;
    @FXML private Label nearExpiryBatchesLabel;
    @FXML private Label lowStockBatchesLabel;
    @FXML private Label totalBatchesLabel;
    @FXML private Label inventoryRecordCount;

    // INVENTORY TABLE

    @FXML private TableView<showBean> inventoryTable;

    @FXML private TableColumn<showBean, String> medicineNameCol;
    @FXML private TableColumn<showBean, String> batchNumberCol;
    @FXML private TableColumn<showBean, Integer> quantityReceivedCol;
    @FXML private TableColumn<showBean, Integer> quantityAvailableCol;
    @FXML private TableColumn<showBean, Double> purchasePriceCol;
    @FXML private TableColumn<showBean, Double> sellingPriceCol;
    @FXML private TableColumn<showBean, LocalDate> expiryDateCol;

    @FXML private TextField searchField;
    @FXML private ComboBox<String> statusFilter;

    private ObservableList<showBean> inventoryList =
            FXCollections.observableArrayList();

    private FilteredList<showBean> filteredList;

    // MEDICINE FIELDS

    @FXML private TextField getMedName;
    @FXML private TextField getGenName;
    @FXML private TextField getManName;
    @FXML private TextField getStrength;

    @FXML private ComboBox<String> getCategory;
    @FXML private ComboBox<String> getDosage;

    @FXML private TextArea getDescription;

    private int fetchedMedicineId = -1;

    // BATCH FIELDS

    @FXML private ComboBox<String> batchMedicine;
    @FXML private TextField batchNumber;

    @FXML private DatePicker manufacturingDate;
    @FXML private DatePicker expiryDate;
    @FXML private DatePicker receivedDate;

    @FXML private TextField quantityReceived;
    @FXML private TextField quantityAvailable;
    @FXML private TextField purchasePrice;
    @FXML private TextField sellingPrice;
    @FXML private TextField pharmacyId;

    @FXML private ComboBox<String> batchStatus;

    private int fetchedBatchId = -1;

    // INITIALIZE

    @FXML
    public void initialize() {

        setupInventoryTable();
        setupDropdowns();

        if (pharmacyId.getText().trim().isEmpty()) {
            pharmacyId.setText("PHARM-001");
        }

        receivedDate.setValue(LocalDate.now());

        loadBatchMedicines();
        loadInventoryTable();
    }

    // DATABASE CONNECTION

    private Connection getConnection() throws SQLException {

        Connection connection = DBConnection.connectToMySql();

        if (connection == null) {
            throw new SQLException("Database connection failed.");
        }

        return connection;
    }

    private void showMessage(String message) {

        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle("Inventory");
        alert.setHeaderText(null);
        alert.setContentText(message);
        alert.showAndWait();
    }

    private void showError(String message) {

        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle("Inventory Error");
        alert.setHeaderText(null);
        alert.setContentText(message);
        alert.showAndWait();
    }

    private String comboText(ComboBox<String> combo) {

        if (combo.isEditable()) {

            String editorText = combo.getEditor().getText().trim();

            if (!editorText.isEmpty()) {
                return editorText;
            }
        }

        String value = combo.getValue();

        return value == null ? "" : value.trim();
    }

    // DROPDOWNS

    private void setupDropdowns() {

        getCategory.setItems(FXCollections.observableArrayList(
                "Tablet", "Capsule", "Syrup", "Injection",
                "Ointment", "Drops", "Other"
        ));

        getDosage.setItems(FXCollections.observableArrayList(
                "Tablet", "Capsule", "Syrup", "Injection",
                "Cream", "Ointment", "Drops", "Other"
        ));

        batchStatus.setItems(FXCollections.observableArrayList(
                "AVAILABLE", "LOW STOCK", "OUT OF STOCK", "EXPIRED"
        ));

        batchStatus.setValue("AVAILABLE");
    }

    // TABLE SETUP

    private void setupInventoryTable() {

        medicineNameCol.setCellValueFactory(
                new PropertyValueFactory<>("medicineName"));

        batchNumberCol.setCellValueFactory(
                new PropertyValueFactory<>("batchNumber"));

        quantityReceivedCol.setCellValueFactory(
                new PropertyValueFactory<>("quantityReceived"));

        quantityAvailableCol.setCellValueFactory(
                new PropertyValueFactory<>("quantityAvailable"));

        purchasePriceCol.setCellValueFactory(
                new PropertyValueFactory<>("purchasePrice"));

        sellingPriceCol.setCellValueFactory(
                new PropertyValueFactory<>("sellingPrice"));

        expiryDateCol.setCellValueFactory(
                new PropertyValueFactory<>("expiryDate"));

        // Search and filter list
        filteredList = new FilteredList<>(inventoryList, p -> true);

        SortedList<showBean> sortedList = new SortedList<>(filteredList);

        sortedList.comparatorProperty().bind(
                inventoryTable.comparatorProperty());

        inventoryTable.setItems(sortedList);

        // Search listener
        searchField.textProperty().addListener(
                (obs, oldValue, newValue) -> applyFilters()
        );

        // Filter options
        statusFilter.setItems(FXCollections.observableArrayList(
                "All",
                "Expired",
                "Near Expiry",
                "Low Stock",
                "Out of Stock",
                "Available"
        ));

        statusFilter.setValue("All");

        statusFilter.valueProperty().addListener(
                (obs, oldValue, newValue) -> applyFilters()
        );

        // Colour rows according to batch status
        inventoryTable.setRowFactory(table -> new TableRow<showBean>() {

            @Override
            protected void updateItem(showBean item, boolean empty) {

                super.updateItem(item, empty);

                if (empty || item == null) {
                    setStyle("");
                    return;
                }

                String status = getInventoryStatus(item);

                if (status.equals("Expired")) {
                    setStyle("-fx-background-color: #ffe1e1;");
                } else if (status.equals("Near Expiry")) {
                    setStyle("-fx-background-color: #fff0d6;");
                } else if (status.equals("Low Stock")) {
                    setStyle("-fx-background-color: #FEF3C7;");
                } else if (status.equals("Out of Stock")) {
                    setStyle("-fx-background-color: #eeeeee;");
                } else {
                    setStyle("");
                }
            }
        });

        // Update visible record count
        filteredList.addListener(
                (javafx.collections.ListChangeListener<showBean>) change -> {
                    inventoryRecordCount.setText(
                            filteredList.size() + " records shown"
                    );
                }
        );
    }

    // GET INVENTORY STATUS

    private String getInventoryStatus(showBean batch) {

        LocalDate today = LocalDate.now();
        LocalDate cutoff = today.plusDays(NEAR_EXPIRY_DAYS);

        if (batch.getExpiryDate() != null
                && batch.getExpiryDate().isBefore(today)) {

            return "Expired";
        }

        if (batch.getExpiryDate() != null
                && !batch.getExpiryDate().isAfter(cutoff)) {

            return "Near Expiry";
        }

        if (batch.getQuantityAvailable() == 0) {
            return "Out of Stock";
        }

        if (batch.getQuantityAvailable() <= LOW_STOCK_THRESHOLD) {
            return "Low Stock";
        }

        return "Available";
    }

    // APPLY SEARCH AND FILTER


    private void applyFilters() {

        String search = searchField.getText() == null
                ? ""
                : searchField.getText().trim().toLowerCase();

        String selectedStatus = statusFilter.getValue();

        filteredList.setPredicate(batch -> {

            boolean matchesSearch =
                    batch.getMedicineName().toLowerCase().contains(search)
                            || batch.getBatchNumber().toLowerCase().contains(search);

            boolean matchesStatus = true;

            if (selectedStatus != null && !selectedStatus.equals("All")) {

                if (selectedStatus.equals("Low Stock")) {
                    matchesStatus = batch.getQuantityAvailable() > 0
                            && batch.getQuantityAvailable() <= 20 && (batch.getExpiryDate() == null
                            || !batch.getExpiryDate().isBefore(LocalDate.now()));;
                } else {
                    matchesStatus = getInventoryStatus(batch).equals(selectedStatus);
                }
            }

            return matchesSearch && matchesStatus;
        });

        inventoryRecordCount.setText(
                filteredList.size() + " records shown"
        );
    }


    // LOAD INVENTORY TABLE

    private void loadInventoryTable() {

        ObservableList<showBean> list =
                FXCollections.observableArrayList();

        String pharmacy = pharmacyId.getText().trim();

        String sql =
                "SELECT m.medicine_name, b.batch_number, " +
                        "b.quantity_received, b.quantity_available, " +
                        "b.purchase_price, b.selling_price, b.expiry_date " +
                        "FROM medicine m " +
                        "INNER JOIN medicine_batch b " +
                        "ON m.medicine_id = b.medicine_id " +
                        "WHERE b.pharmacy_id = ? " +
                        "ORDER BY m.medicine_name";

        try (Connection con = getConnection();
             PreparedStatement pst = con.prepareStatement(sql)) {

            pst.setString(1, pharmacy);

            try (ResultSet rs = pst.executeQuery()) {

                while (rs.next()) {

                    LocalDate expiry = null;

                    if (rs.getDate("expiry_date") != null) {
                        expiry = rs.getDate("expiry_date").toLocalDate();
                    }

                    showBean obj = new showBean(
                            rs.getString("medicine_name"),
                            rs.getString("batch_number"),
                            rs.getInt("quantity_received"),
                            rs.getInt("quantity_available"),
                            rs.getDouble("purchase_price"),
                            rs.getDouble("selling_price"),
                            expiry
                    );

                    list.add(obj);
                }
            }

            inventoryList.setAll(list);

            applyFilters();
            updateSummaryCards();

        } catch (SQLException e) {

            e.printStackTrace();
            showError("Could not load inventory records.");
        }
    }

    // KPI CALCULATIONS

    private void updateSummaryCards() {

        LocalDate today = LocalDate.now();
        LocalDate cutoff = today.plusDays(NEAR_EXPIRY_DAYS);

        long expiredCount = inventoryList.stream()
                .filter(b -> b.getExpiryDate() != null
                        && b.getExpiryDate().isBefore(today))
                .count();

        long nearExpiryCount = inventoryList.stream()
                .filter(b -> b.getExpiryDate() != null
                        && !b.getExpiryDate().isBefore(today)
                        && !b.getExpiryDate().isAfter(cutoff))
                .count();

        long lowStockCount = inventoryList.stream()
                .filter(batch -> batch.getQuantityAvailable() > 0
                        && batch.getQuantityAvailable() <= 20
                        && (batch.getExpiryDate() == null
                        || !batch.getExpiryDate().isBefore(LocalDate.now())))
                .count();

        expiredBatchesLabel.setText(String.valueOf(expiredCount));
        nearExpiryBatchesLabel.setText(String.valueOf(nearExpiryCount));
        lowStockBatchesLabel.setText(String.valueOf(lowStockCount));
        totalBatchesLabel.setText(String.valueOf(inventoryList.size()));
    }

    // REFRESH INVENTORY

    @FXML
    void refreshInventory(ActionEvent event) {

        loadBatchMedicines();
        loadInventoryTable();

        showMessage("Inventory refreshed successfully.");
    }

    // MEDICINE SAVE

    @FXML
    void doSave(ActionEvent event) {

        String medName = getMedName.getText().trim();

        if (medName.isEmpty()) {
            showMessage("Enter medicine name.");
            return;
        }

        String sql =
                "INSERT INTO medicine " +
                        "(medicine_name, generic_name, manufacturer_name, " +
                        "category, strength, dosage_form, description) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?)";

        try (Connection con = getConnection();
             PreparedStatement pst = con.prepareStatement(sql)) {

            pst.setString(1, medName);
            pst.setString(2, getGenName.getText().trim());
            pst.setString(3, getManName.getText().trim());
            pst.setString(4, comboText(getCategory));
            pst.setString(5, getStrength.getText().trim());
            pst.setString(6, comboText(getDosage));
            pst.setString(7, getDescription.getText().trim());

            pst.executeUpdate();

            showMessage("Medicine saved successfully.");

            clearMedicineForm();
            loadBatchMedicines();

        } catch (SQLException e) {

            e.printStackTrace();
            showError("Could not save medicine.");
        }
    }

    // MEDICINE FETCH

    @FXML
    void doFetch(ActionEvent event) {

        String medName = getMedName.getText().trim();

        if (medName.isEmpty()) {
            showMessage("Enter medicine name first.");
            return;
        }

        String sql =
                "SELECT * FROM medicine WHERE medicine_name = ?";

        try (Connection con = getConnection();
             PreparedStatement pst = con.prepareStatement(sql)) {

            pst.setString(1, medName);

            try (ResultSet rs = pst.executeQuery()) {

                if (rs.next()) {

                    fetchedMedicineId = rs.getInt("medicine_id");

                    getGenName.setText(rs.getString("generic_name"));
                    getManName.setText(rs.getString("manufacturer_name"));
                    getCategory.setValue(rs.getString("category"));
                    getStrength.setText(rs.getString("strength"));
                    getDosage.setValue(rs.getString("dosage_form"));
                    getDescription.setText(rs.getString("description"));

                    showMessage("Medicine found.");

                } else {

                    fetchedMedicineId = -1;
                    showMessage("Medicine not found.");
                }
            }

        } catch (SQLException e) {

            e.printStackTrace();
            showError("Could not fetch medicine.");
        }
    }

    // MEDICINE UPDATE

    @FXML
    void doUpdate(ActionEvent event) {

        if (fetchedMedicineId == -1) {
            showMessage("Fetch a medicine before updating.");
            return;
        }

        String medName = getMedName.getText().trim();

        if (medName.isEmpty()) {
            showMessage("Medicine name cannot be empty.");
            return;
        }

        String sql =
                "UPDATE medicine SET medicine_name = ?, " +
                        "generic_name = ?, manufacturer_name = ?, " +
                        "category = ?, strength = ?, dosage_form = ?, " +
                        "description = ? WHERE medicine_id = ?";

        try (Connection con = getConnection();
             PreparedStatement pst = con.prepareStatement(sql)) {

            pst.setString(1, medName);
            pst.setString(2, getGenName.getText().trim());
            pst.setString(3, getManName.getText().trim());
            pst.setString(4, comboText(getCategory));
            pst.setString(5, getStrength.getText().trim());
            pst.setString(6, comboText(getDosage));
            pst.setString(7, getDescription.getText().trim());
            pst.setInt(8, fetchedMedicineId);

            int count = pst.executeUpdate();

            if (count > 0) {

                showMessage("Medicine updated successfully.");

                fetchedMedicineId = -1;
                loadBatchMedicines();
                loadInventoryTable();

            } else {

                showMessage("Medicine not found.");
            }

        } catch (SQLException e) {

            e.printStackTrace();
            showError("Could not update medicine.");
        }
    }

    // MEDICINE DELETE

    @FXML
    void doDelete(ActionEvent event) {

        if (fetchedMedicineId == -1) {
            showMessage("Fetch a medicine before deleting.");
            return;
        }

        String sql =
                "DELETE FROM medicine WHERE medicine_id = ?";

        try (Connection con = getConnection();
             PreparedStatement pst = con.prepareStatement(sql)) {

            pst.setInt(1, fetchedMedicineId);

            int count = pst.executeUpdate();

            if (count > 0) {

                showMessage("Medicine deleted successfully.");

                clearMedicineForm();
                loadBatchMedicines();
                loadInventoryTable();

            } else {

                showMessage("Medicine not found.");
            }

        } catch (SQLException e) {

            e.printStackTrace();

            showError(
                    "Could not delete medicine. It may have linked batches."
            );
        }
    }

    // CLEAR MEDICINE FORM

    @FXML
    void doClear(ActionEvent event) {
        clearMedicineForm();
    }

    private void clearMedicineForm() {

        getMedName.clear();
        getGenName.clear();
        getManName.clear();
        getStrength.clear();
        getDescription.clear();

        getCategory.setValue(null);
        getCategory.getEditor().clear();

        getDosage.setValue(null);
        getDosage.getEditor().clear();

        fetchedMedicineId = -1;
    }

    // LOAD MEDICINES IN BATCH DROPDOWN

    private void loadBatchMedicines() {

        ObservableList<String> items =
                FXCollections.observableArrayList();

        String sql =
                "SELECT medicine_id, medicine_name " +
                        "FROM medicine ORDER BY medicine_name";

        try (Connection con = getConnection();
             PreparedStatement pst = con.prepareStatement(sql);
             ResultSet rs = pst.executeQuery()) {

            while (rs.next()) {

                int id = rs.getInt("medicine_id");
                String name = rs.getString("medicine_name");

                items.add(id + " - " + name);
            }

            batchMedicine.setItems(items);

        } catch (SQLException e) {

            e.printStackTrace();
            showError("Could not load medicine dropdown.");
        }
    }

    private int getSelectedMedicineId() {

        String selected = batchMedicine.getValue();

        if (selected == null || !selected.contains(" - ")) {
            return -1;
        }

        try {

            return Integer.parseInt(
                    selected.substring(0, selected.indexOf(" - ")).trim()
            );

        } catch (NumberFormatException e) {

            return -1;
        }
    }

    private String getSelectedMedicineName() {

        String selected = batchMedicine.getValue();

        if (selected == null || !selected.contains(" - ")) {
            return null;
        }

        return selected.substring(
                selected.indexOf(" - ") + 3
        ).trim();
    }

    // BATCH VALIDATION

    private boolean validateBatchFields() {

        if (getSelectedMedicineId() == -1
                || batchNumber.getText().trim().isEmpty()
                || manufacturingDate.getValue() == null
                || expiryDate.getValue() == null
                || quantityReceived.getText().trim().isEmpty()
                || purchasePrice.getText().trim().isEmpty()
                || sellingPrice.getText().trim().isEmpty()
                || pharmacyId.getText().trim().isEmpty()
                || batchStatus.getValue() == null) {

            showMessage("Please fill all required batch fields.");
            return false;
        }

        if (manufacturingDate.getValue().isAfter(expiryDate.getValue())) {

            showMessage("Manufacturing date cannot be after expiry date.");
            return false;
        }

        if (receivedDate.getValue() != null
                && receivedDate.getValue().isBefore(manufacturingDate.getValue())) {

            showMessage("Received date cannot be before manufacturing date.");
            return false;
        }

        try {

            int received = Integer.parseInt(
                    quantityReceived.getText().trim());

            int available = quantityAvailable.getText().trim().isEmpty()
                    ? received
                    : Integer.parseInt(quantityAvailable.getText().trim());

            double purchase = Double.parseDouble(
                    purchasePrice.getText().trim());

            double selling = Double.parseDouble(
                    sellingPrice.getText().trim());

            if (received < 0 || available < 0 || available > received) {

                showMessage(
                        "Available quantity must be between 0 and received quantity."
                );

                return false;
            }

            if (purchase < 0 || selling < 0) {

                showMessage("Prices cannot be negative.");
                return false;
            }

        } catch (NumberFormatException e) {

            showMessage("Enter valid numbers for quantity and prices.");
            return false;
        }

        return true;
    }

    // SAVE BATCH

    @FXML
    void doSaveBatch(ActionEvent event) {

        if (!validateBatchFields()) {
            return;
        }

        int medicineId = getSelectedMedicineId();
        String medicineName = getSelectedMedicineName();

        int received = Integer.parseInt(quantityReceived.getText().trim());

        int available = quantityAvailable.getText().trim().isEmpty()
                ? received
                : Integer.parseInt(quantityAvailable.getText().trim());

        double purchase = Double.parseDouble(purchasePrice.getText().trim());
        double selling = Double.parseDouble(sellingPrice.getText().trim());

        String sql =
                "INSERT INTO medicine_batch " +
                        "(medicine_id, batch_number, manufacturing_date, expiry_date, " +
                        "quantity_received, purchase_price, pharmacy_id, status, " +
                        "quantity_available, selling_price, received_date, medicine_name) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

        try (Connection con = getConnection();
             PreparedStatement pst = con.prepareStatement(sql)) {

            pst.setInt(1, medicineId);
            pst.setString(2, batchNumber.getText().trim());

            pst.setDate(3, java.sql.Date.valueOf(manufacturingDate.getValue()));
            pst.setDate(4, java.sql.Date.valueOf(expiryDate.getValue()));

            pst.setInt(5, received);
            pst.setDouble(6, purchase);
            pst.setString(7, pharmacyId.getText().trim());
            pst.setString(8, batchStatus.getValue());
            pst.setInt(9, available);
            pst.setDouble(10, selling);

            if (receivedDate.getValue() == null) {
                pst.setNull(11, java.sql.Types.DATE);
            } else {
                pst.setDate(11, java.sql.Date.valueOf(receivedDate.getValue()));
            }

            pst.setString(12, medicineName);

            // Save first, then refresh
            pst.executeUpdate();

            ExpiryService.getInstance().invalidateCache();

            showMessage("Batch saved successfully.");

            loadInventoryTable();
            clearBatchForm();

        } catch (SQLException e) {

            e.printStackTrace();
            showError("Could not save batch. Check the batch number and database constraints.");
        }
    }

    // FETCH BATCH

    @FXML
    void doFetchBatch(ActionEvent event) {

        String number = batchNumber.getText().trim();
        String pharmacy = pharmacyId.getText().trim();

        if (number.isEmpty() || pharmacy.isEmpty()) {
            showMessage("Enter batch number and pharmacy ID first.");
            return;
        }

        String sql =
                "SELECT * FROM medicine_batch " +
                        "WHERE batch_number = ? AND pharmacy_id = ?";

        try (Connection con = getConnection();
             PreparedStatement pst = con.prepareStatement(sql)) {

            pst.setString(1, number);
            pst.setString(2, pharmacy);

            try (ResultSet rs = pst.executeQuery()) {

                if (rs.next()) {

                    fetchedBatchId = rs.getInt("batch_id");

                    int medicineId = rs.getInt("medicine_id");

                    for (String item : batchMedicine.getItems()) {

                        if (item.startsWith(medicineId + " - ")) {
                            batchMedicine.setValue(item);
                            break;
                        }
                    }

                    manufacturingDate.setValue(
                            rs.getDate("manufacturing_date").toLocalDate());

                    expiryDate.setValue(
                            rs.getDate("expiry_date").toLocalDate());

                    quantityReceived.setText(
                            String.valueOf(rs.getInt("quantity_received")));

                    quantityAvailable.setText(
                            String.valueOf(rs.getInt("quantity_available")));

                    purchasePrice.setText(
                            rs.getBigDecimal("purchase_price").toString());

                    sellingPrice.setText(
                            rs.getBigDecimal("selling_price").toString());

                    batchStatus.setValue(rs.getString("status"));

                    if (rs.getDate("received_date") == null) {
                        receivedDate.setValue(null);
                    } else {
                        receivedDate.setValue(
                                rs.getDate("received_date").toLocalDate());
                    }

                    showMessage("Batch found successfully.");

                } else {

                    fetchedBatchId = -1;
                    showMessage("Batch not found.");
                }
            }

        } catch (SQLException e) {

            e.printStackTrace();
            showError("Could not fetch batch.");
        }
    }

    // UPDATE BATCH

    @FXML
    void doUpdateBatch(ActionEvent event) {

        if (fetchedBatchId == -1) {
            showMessage("Fetch a batch before updating.");
            return;
        }

        if (!validateBatchFields()) {
            return;
        }

        int medicineId = getSelectedMedicineId();
        String medicineName = getSelectedMedicineName();

        int received = Integer.parseInt(quantityReceived.getText().trim());

        int available = quantityAvailable.getText().trim().isEmpty()
                ? received
                : Integer.parseInt(quantityAvailable.getText().trim());

        double purchase = Double.parseDouble(purchasePrice.getText().trim());
        double selling = Double.parseDouble(sellingPrice.getText().trim());

        String sql =
                "UPDATE medicine_batch SET " +
                        "medicine_id = ?, batch_number = ?, manufacturing_date = ?, " +
                        "expiry_date = ?, quantity_received = ?, purchase_price = ?, " +
                        "status = ?, quantity_available = ?, selling_price = ?, " +
                        "received_date = ?, medicine_name = ? " +
                        "WHERE batch_id = ?";

        try (Connection con = getConnection();
             PreparedStatement pst = con.prepareStatement(sql)) {

            pst.setInt(1, medicineId);
            pst.setString(2, batchNumber.getText().trim());

            pst.setDate(3, java.sql.Date.valueOf(manufacturingDate.getValue()));
            pst.setDate(4, java.sql.Date.valueOf(expiryDate.getValue()));

            pst.setInt(5, received);
            pst.setDouble(6, purchase);
            pst.setString(7, batchStatus.getValue());
            pst.setInt(8, available);
            pst.setDouble(9, selling);

            if (receivedDate.getValue() == null) {
                pst.setNull(10, java.sql.Types.DATE);
            } else {
                pst.setDate(10, java.sql.Date.valueOf(receivedDate.getValue()));
            }

            pst.setString(11, medicineName);
            pst.setInt(12, fetchedBatchId);

            int count = pst.executeUpdate();

            if (count > 0) {

                showMessage("Batch updated successfully.");

                ExpiryService.getInstance().invalidateCache();

                fetchedBatchId = -1;
                loadInventoryTable();

            } else {

                showMessage("Batch not found.");
            }

        } catch (SQLException e) {

            e.printStackTrace();
            showError("Could not update batch.");
        }
    }

    // DELETE BATCH

    @FXML
    void doDeleteBatch(ActionEvent event) {

        if (fetchedBatchId == -1) {
            showMessage("Fetch a batch before deleting.");
            return;
        }

        String sql =
                "DELETE FROM medicine_batch WHERE batch_id = ?";

        try (Connection con = getConnection();
             PreparedStatement pst = con.prepareStatement(sql)) {

            pst.setInt(1, fetchedBatchId);

            int count = pst.executeUpdate();

            if (count > 0) {

                showMessage("Batch deleted successfully.");

                ExpiryService.getInstance().invalidateCache();

                fetchedBatchId = -1;
                loadInventoryTable();
                clearBatchForm();

            } else {

                showMessage("Batch not found.");
            }

        } catch (SQLException e) {

            e.printStackTrace();
            showError("Could not delete batch.");
        }
    }

    // CLEAR BATCH FORM

    @FXML
    void doClearBatch(ActionEvent event) {
        clearBatchForm();
    }

    private void clearBatchForm() {

        batchMedicine.setValue(null);
        batchNumber.clear();

        manufacturingDate.setValue(null);
        expiryDate.setValue(null);

        quantityReceived.clear();
        quantityAvailable.clear();

        purchasePrice.clear();
        sellingPrice.clear();

        pharmacyId.setText(
                SessionContext.getCurrentPharmacyId("PHARM-001")
        );

        batchStatus.setValue("AVAILABLE");
        receivedDate.setValue(LocalDate.now());

        fetchedBatchId = -1;
    }

    // EXPORT INVENTORY TO CSV

    @FXML
    void exportInventoryToCsv(ActionEvent event) {

        FileChooser chooser = new FileChooser();
        chooser.setTitle("Export Inventory");

        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter("CSV Files", "*.csv")
        );

        chooser.setInitialFileName("inventory.csv");

        File file = chooser.showSaveDialog(
                inventoryTable.getScene().getWindow()
        );

        if (file == null) {
            return;
        }

        List<String[]> rows = new ArrayList<>();

        rows.add(new String[]{
                "Medicine Name", "Batch Number",
                "Manufacturing Date", "Expiry Date",
                "Quantity Received", "Quantity Available",
                "Purchase Price", "Selling Price",
                "Pharmacy ID", "Status", "Received Date"
        });

        // Get the records currently visible after filtering
        Set<String> visibleBatches = new HashSet<>();

        for (showBean item : filteredList) {

            visibleBatches.add(
                    item.getMedicineName() + "|" + item.getBatchNumber()
            );
        }

        String sql =
                "SELECT m.medicine_name, b.batch_number, " +
                        "b.manufacturing_date, b.expiry_date, " +
                        "b.quantity_received, b.quantity_available, " +
                        "b.purchase_price, b.selling_price, " +
                        "b.pharmacy_id, b.status, b.received_date " +
                        "FROM medicine m INNER JOIN medicine_batch b " +
                        "ON m.medicine_id = b.medicine_id " +
                        "WHERE b.pharmacy_id = ? " +
                        "ORDER BY m.medicine_name";

        try (Connection con = getConnection();
             PreparedStatement pst = con.prepareStatement(sql)) {

            pst.setString(1, pharmacyId.getText().trim());

            try (ResultSet rs = pst.executeQuery()) {

                while (rs.next()) {

                    String medicine = rs.getString("medicine_name");
                    String number = rs.getString("batch_number");

                    String key = medicine + "|" + number;

                    if (visibleBatches.contains(key)) {

                        rows.add(new String[]{
                                medicine,
                                number,
                                rs.getString("manufacturing_date"),
                                rs.getString("expiry_date"),
                                rs.getString("quantity_received"),
                                rs.getString("quantity_available"),
                                rs.getString("purchase_price"),
                                rs.getString("selling_price"),
                                rs.getString("pharmacy_id"),
                                rs.getString("status"),
                                rs.getString("received_date")
                        });
                    }
                }
            }

            InventoryCsvHandler.writeCSV(file, rows);

            showMessage(
                    (rows.size() - 1) + " visible records exported successfully."
            );

        } catch (SQLException | IOException e) {

            e.printStackTrace();
            showError("Could not export inventory.");
        }
    }

    // IMPORT INVENTORY FROM CSV

    @FXML
    void importInventoryFromCsv(ActionEvent event) {

        FileChooser chooser = new FileChooser();
        chooser.setTitle("Import Inventory CSV");

        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter("CSV Files", "*.csv")
        );

        File file = chooser.showOpenDialog(
                inventoryTable.getScene().getWindow()
        );

        if (file == null) {
            return;
        }

        try {

            List<String[]> rows = InventoryCsvHandler.readCSV(file);

            if (rows.size() < 2) {
                showError("CSV file has no inventory records.");
                return;
            }

            String[] expectedHeader = {
                    "Medicine Name", "Batch Number",
                    "Manufacturing Date", "Expiry Date",
                    "Quantity Received", "Quantity Available",
                    "Purchase Price", "Selling Price",
                    "Pharmacy ID", "Status", "Received Date"
            };

            if (!Arrays.equals(rows.get(0), expectedHeader)) {
                showError("Invalid CSV format. Please use the exported template.");
                return;
            }

            // Validate all records before importing

            for (int i = 1; i < rows.size(); i++) {

                String[] row = rows.get(i);

                if (row.length != 11) {
                    showError("Invalid data at CSV row " + (i + 1));
                    return;
                }

                try {

                    if (row[0].trim().isEmpty()
                            || row[1].trim().isEmpty()
                            || row[2].trim().isEmpty()
                            || row[3].trim().isEmpty()
                            || row[4].trim().isEmpty()
                            || row[6].trim().isEmpty()
                            || row[7].trim().isEmpty()
                            || row[8].trim().isEmpty()
                            || row[9].trim().isEmpty()) {

                        throw new IllegalArgumentException();
                    }

                    LocalDate manufacturing = LocalDate.parse(row[2]);
                    LocalDate expiry = LocalDate.parse(row[3]);

                    if (manufacturing.isAfter(expiry)) {
                        throw new IllegalArgumentException();
                    }

                    int received = Integer.parseInt(row[4]);

                    int available = row[5].trim().isEmpty()
                            ? received
                            : Integer.parseInt(row[5]);

                    double purchase = Double.parseDouble(row[6]);
                    double selling = Double.parseDouble(row[7]);

                    if (received < 0 || available < 0
                            || available > received
                            || purchase < 0 || selling < 0) {

                        throw new IllegalArgumentException();
                    }

                    if (!row[9].equals("AVAILABLE")
                            && !row[9].equals("LOW STOCK")
                            && !row[9].equals("OUT OF STOCK")
                            && !row[9].equals("EXPIRED")) {

                        throw new IllegalArgumentException();
                    }

                    if (!row[10].trim().isEmpty()) {

                        LocalDate receivedDateValue =
                                LocalDate.parse(row[10]);

                        if (receivedDateValue.isBefore(manufacturing)) {
                            throw new IllegalArgumentException();
                        }
                    }

                } catch (RuntimeException e) {

                    showError("Invalid data at CSV row " + (i + 1)
                            + ". Check dates, quantities and prices.");
                    return;
                }
            }

            // Preview imported records

            ObservableList<showBean> preview =
                    FXCollections.observableArrayList();

            for (int i = 1; i < rows.size(); i++) {

                String[] row = rows.get(i);

                preview.add(new showBean(
                        row[0],
                        row[1],
                        Integer.parseInt(row[4]),
                        row[5].trim().isEmpty()
                                ? Integer.parseInt(row[4])
                                : Integer.parseInt(row[5]),
                        Double.parseDouble(row[6]),
                        Double.parseDouble(row[7]),
                        LocalDate.parse(row[3])
                ));
            }

            inventoryList.setAll(preview);

            applyFilters();
            updateSummaryCards();

            // Ask before saving to database

            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
            confirm.setTitle("Confirm Import");
            confirm.setHeaderText("Import inventory records?");
            confirm.setContentText(
                    preview.size() + " records will be added to the database."
            );

            if (confirm.showAndWait().orElse(ButtonType.CANCEL)
                    != ButtonType.OK) {

                loadInventoryTable();
                return;
            }

            insertImportedRows(rows);

        } catch (IOException e) {

            e.printStackTrace();
            showError("Could not read the CSV file.");
        }
    }

    // INSERT IMPORTED RECORDS INTO DATABASE

    private void insertImportedRows(List<String[]> rows) {

        String medicineSql =
                "SELECT medicine_id FROM medicine WHERE medicine_name = ?";

        String insertSql =
                "INSERT INTO medicine_batch " +
                        "(medicine_id, batch_number, manufacturing_date, expiry_date, " +
                        "quantity_received, purchase_price, pharmacy_id, status, " +
                        "quantity_available, selling_price, received_date, medicine_name) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

        try (Connection con = getConnection()) {

            con.setAutoCommit(false);

            try (PreparedStatement medicinePst =
                         con.prepareStatement(medicineSql);
                 PreparedStatement insertPst =
                         con.prepareStatement(insertSql)) {

                for (int i = 1; i < rows.size(); i++) {

                    String[] row = rows.get(i);

                    medicinePst.setString(1, row[0]);

                    int medicineId;

                    try (ResultSet rs = medicinePst.executeQuery()) {

                        if (!rs.next()) {
                            throw new SQLException(
                                    "Medicine not found: " + row[0]
                            );
                        }

                        medicineId = rs.getInt("medicine_id");
                    }

                    insertPst.setInt(1, medicineId);
                    insertPst.setString(2, row[1]);
                    insertPst.setDate(3,
                            java.sql.Date.valueOf(row[2]));
                    insertPst.setDate(4,
                            java.sql.Date.valueOf(row[3]));
                    insertPst.setInt(5,
                            Integer.parseInt(row[4]));
                    insertPst.setDouble(6,
                            Double.parseDouble(row[6]));
                    insertPst.setString(7, row[8]);
                    insertPst.setString(8, row[9]);
                    insertPst.setInt(9,
                            row[5].trim().isEmpty()
                                    ? Integer.parseInt(row[4])
                                    : Integer.parseInt(row[5]));
                    insertPst.setDouble(10,
                            Double.parseDouble(row[7]));

                    if (row[10].trim().isEmpty()) {
                        insertPst.setNull(11, java.sql.Types.DATE);
                    } else {
                        insertPst.setDate(11,
                                java.sql.Date.valueOf(row[10]));
                    }

                    insertPst.setString(12, row[0]);

                    insertPst.executeUpdate();
                }

                con.commit();

            } catch (Exception e) {

                con.rollback();
                throw e;

            } finally {

                con.setAutoCommit(true);
            }

            ExpiryService.getInstance().invalidateCache();

            loadBatchMedicines();
            loadInventoryTable();

            showMessage("Inventory imported successfully!");

        } catch (Exception e) {

            e.printStackTrace();

            loadInventoryTable();

            showError("Import failed: " + e.getMessage()
                    + "\nNo records were imported.");
        }
    }
}
