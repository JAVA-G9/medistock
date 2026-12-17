package org.example.medistock.service.expiry;

import org.example.medistock.model.ExpiryRecord;
import org.example.medistock.model.MedicineBatch;
import org.example.medistock.model.Notification;
import org.example.medistock.service.notifications.NotificationService;
import org.example.medistock.util.DBConnection;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.StreamTokenizer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Service for medicine batch expiration tracking, automated risk classification,
 * threshold notifications, batch CRUD lifecycle, Stream-based reporting, and file import/export.
 * Owned by Member 4 (Expiry, Notifications &amp; Reports).
 * <p>
 * Guided Java Project Architecture:
 * <ul>
 *   <li><b>Problem Definition:</b> Track perishable medicine batches across pharmacies, detect
 *       expired/near-expiry stock early, and support quarantine disposal or date corrections.</li>
 *   <li><b>Collections Choice:</b> Thread-safe {@link CopyOnWriteArrayList} ({@code dbCache}) for
 *       non-blocking UI reads alongside {@link ConcurrentHashMap#newKeySet()} for alert deduplication.</li>
 *   <li><b>Persistence Choice:</b> Real-time TiDB Cloud / MySQL JDBC persistence with local cache
 *       fallback plus CSV character-stream, {@link StreamTokenizer}, and byte-stream file persistence.</li>
 * </ul>
 * </p>
 */
public class ExpiryService {

    /**
     * Functional interface for classifying days remaining into an {@link ExpiryRecord.ExpiryStatus}.
     */
    @FunctionalInterface
    public interface ExpiryStatusClassifier {
        ExpiryRecord.ExpiryStatus classify(long daysRemaining);
    }

    /**
     * Functional interface for validating domain objects before persistence or import.
     *
     * @param <T> type of item to validate
     */
    @FunctionalInterface
    public interface BatchValidator<T> {
        void validate(T item) throws IllegalArgumentException;
    }

    /**
     * Generic paginated result container demonstrating type-safe generic classes and diamond operator usage.
     *
     * @param <T> element type in the page
     */
    public static class PagedResult<T> {
        private final List<T> items;
        private final int pageIndex;
        private final int pageSize;
        private final long totalElements;
        private final int totalPages;

        public PagedResult(List<T> items, int pageIndex, int pageSize, long totalElements) {
            this.items = Collections.unmodifiableList(new ArrayList<>(items));
            this.pageIndex = pageIndex;
            this.pageSize = pageSize;
            this.totalElements = totalElements;
            this.totalPages = pageSize > 0 ? (int) Math.ceil((double) totalElements / pageSize) : 0;
        }

        public List<T> getItems() { return items; }
        public int getPageIndex() { return pageIndex; }
        public int getPageSize() { return pageSize; }
        public long getTotalElements() { return totalElements; }
        public int getTotalPages() { return totalPages; }
    }

    /**
     * Generic result wrapper for file import/export workflows containing parsed items and validation errors.
     *
     * @param <T> record type processed during file I/O
     */
    public static class FileOperationResult<T> {
        private final List<T> records;
        private final List<String> validationErrors;
        private final int processedCount;

        public FileOperationResult(List<T> records, List<String> validationErrors, int processedCount) {
            this.records = Collections.unmodifiableList(new ArrayList<>(records));
            this.validationErrors = Collections.unmodifiableList(new ArrayList<>(validationErrors));
            this.processedCount = processedCount;
        }

        public List<T> getRecords() { return records; }
        public List<String> getValidationErrors() { return validationErrors; }
        public int getProcessedCount() { return processedCount; }
        public boolean hasErrors() { return !validationErrors.isEmpty(); }
    }

    /**
     * Stream-computed summary of expiry status counts, valuation, and distinct tracked medicines.
     */
    public static class ExpirySummary {
        private final long totalBatches;
        private final int totalUnits;
        private final double totalValue;
        private final double urgentAtRiskValue;
        private final List<String> distinctMedicines;
        private final Map<ExpiryRecord.ExpiryStatus, Long> statusCounts;

        public ExpirySummary(long totalBatches, int totalUnits, double totalValue, double urgentAtRiskValue,
                             List<String> distinctMedicines, Map<ExpiryRecord.ExpiryStatus, Long> statusCounts) {
            this.totalBatches = totalBatches;
            this.totalUnits = totalUnits;
            this.totalValue = totalValue;
            this.urgentAtRiskValue = urgentAtRiskValue;
            this.distinctMedicines = Collections.unmodifiableList(new ArrayList<>(distinctMedicines));
            this.statusCounts = Collections.unmodifiableMap(new EnumMap<>(statusCounts));
        }

        public long getTotalBatches() { return totalBatches; }
        public int getTotalUnits() { return totalUnits; }
        public double getTotalValue() { return totalValue; }
        public double getUrgentAtRiskValue() { return urgentAtRiskValue; }
        public List<String> getDistinctMedicines() { return distinctMedicines; }
        public Map<ExpiryRecord.ExpiryStatus, Long> getStatusCounts() { return statusCounts; }
    }

    private static final long CACHE_TTL_MS = 300_000; // 5-minute memory cache for 0ms instant tab switching
    private static final int SNAPSHOT_MAGIC = 0x4D454449; // "MEDI"
    private static final int SNAPSHOT_VERSION = 1;

    private static final ExpiryStatusClassifier DEFAULT_CLASSIFIER = ExpiryRecord.ExpiryStatus::fromDaysRemaining;
    private static final BatchValidator<MedicineBatch> DEFAULT_BATCH_VALIDATOR = ExpiryService::validateBatch;

    private static ExpiryService instance;
    private final NotificationService notificationService;
    private final List<MedicineBatch> dbCache = new CopyOnWriteArrayList<>();
    private final Set<String> notifiedBatchKeys = ConcurrentHashMap.newKeySet();
    private volatile String cachedPharmacyId = null;
    private volatile long lastFetchTime = 0;
    private boolean tablesInitialized = false;

    public ExpiryService() {
        this(NotificationService.getInstance(), true);
    }

    public ExpiryService(NotificationService notificationService) {
        this(notificationService, true);
    }

    public ExpiryService(NotificationService notificationService, boolean initializeDb) {
        this.notificationService = notificationService;
        if (initializeDb) {
            initDatabase();
        }
    }
    /* singleton design pattern*/
    public static synchronized ExpiryService getInstance() {
        if (instance == null) {
            instance = new ExpiryService();
        }
        return instance;
    }

    private synchronized void initDatabase() {
        if (tablesInitialized) return;
        try (Connection con = DBConnection.connectToMySql()) {
            if (con != null) {
                try (Statement st = con.createStatement()) {
                    String ddl = """
                       CREATE TABLE IF NOT EXISTS medicine_batch (
                           batch_id INT AUTO_INCREMENT PRIMARY KEY,
                           medicine_id INT NOT NULL,
                           medicine_name VARCHAR(255) NOT NULL,
                           batch_number VARCHAR(100) NOT NULL UNIQUE,
                           manufacturing_date DATE NOT NULL,
                           expiry_date DATE NOT NULL,

                           quantity_received INT NOT NULL DEFAULT 0,
                           quantity_available INT NOT NULL DEFAULT 0,

                           purchase_price DECIMAL(10,2) NOT NULL DEFAULT 0.00,
                           selling_price DECIMAL(10,2) NOT NULL DEFAULT 0.00,

                           pharmacy_id VARCHAR(50) NOT NULL DEFAULT 'PHARM-001',
                           status VARCHAR(50) NOT NULL DEFAULT 'AVAILABLE',
                           received_date DATE NULL,

                           INDEX idx_expiry (expiry_date),
                           INDEX idx_pharmacy (pharmacy_id),
                           INDEX idx_medicine (medicine_id)
                       );
                    """;
                    st.executeUpdate(ddl);
                    System.out.println("[ExpiryService] Table 'medicine_batch' verified in TiDB Cloud.");
                    tablesInitialized = true;
                }
            }
        } catch (Exception e) {
            System.err.println("[ExpiryService] DB table initialization error: " + e.getMessage());
        }
    }

    // =========================================================================
    // Input Validation & Generic Collection Utilities
    // =========================================================================

    /**
     * Validates a {@link MedicineBatch} before persistence or collection insertion.
     *
     * @param batch batch to validate
     * @throws IllegalArgumentException if required fields or bounds are invalid
     */
    public static void validateBatch(MedicineBatch batch) {
        if (batch == null) {
            throw new IllegalArgumentException("MedicineBatch cannot be null.");
        }
        requireNonBlank(batch.getBatchNumber(), "batchNumber");
        requireNonBlank(batch.getMedicineName(), "medicineName");
        requireNonBlank(batch.getPharmacyId(), "pharmacyId");

        if (batch.getMedicineId() < 0) {
            throw new IllegalArgumentException("medicineId cannot be negative: " + batch.getMedicineId());
        }
        if (batch.getExpiryDate() == null) {
            throw new IllegalArgumentException("expiryDate cannot be null.");
        }
        if (batch.getManufacturingDate() == null) {
            throw new IllegalArgumentException("manufacturingDate cannot be null.");
        }
        if (batch.getManufacturingDate().isAfter(batch.getExpiryDate())) {
            throw new IllegalArgumentException("manufacturingDate (" + batch.getManufacturingDate()
                    + ") cannot be after expiryDate (" + batch.getExpiryDate() + ").");
        }
        if (batch.getQuantity() < 0) {
            throw new IllegalArgumentException("quantity cannot be negative: " + batch.getQuantity());
        }
        if (batch.getUnitPrice() < 0 || Double.isNaN(batch.getUnitPrice()) || Double.isInfinite(batch.getUnitPrice())) {
            throw new IllegalArgumentException("unitPrice must be a non-negative finite number.");
        }
    }

    private static String requireNonBlank(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be null or blank.");
        }
        return value.trim();
    }

    /**
     * Generic pagination helper using upper-bounded wildcard {@code ? extends T} and Stream {@code skip/limit}.
     */
    public static <T> List<T> paginateList(List<? extends T> source, int pageIndex, int pageSize) {
        if (source == null || source.isEmpty() || pageSize <= 0 || pageIndex < 0) {
            return new ArrayList<>();
        }
        long offset = (long) pageIndex * pageSize;
        if (offset >= source.size()) {
            return new ArrayList<>();
        }
        return source.stream()
                .skip(offset)
                .limit(pageSize)
                .collect(Collectors.toCollection(ArrayList::new));
    }

    /**
     * Bounded generic method filtering urgent items from any {@link ExpiryRecord} subtype collection.
     */
    public static <T extends ExpiryRecord> List<T> filterUrgentOnly(Collection<? extends T> records) {
        if (records == null || records.isEmpty()) {
            return new ArrayList<>();
        }
        return records.stream()
                .filter(Objects::nonNull)
                .filter(ExpiryRecord::isUrgent)
                .sorted()
                .collect(Collectors.toCollection(ArrayList::new));
    }

    /**
     * Bounded generic method computing aggregate financial value across any {@link ExpiryRecord} collection.
     */
    public static <T extends ExpiryRecord> double sumRecordValues(Collection<? extends T> records) {
        if (records == null || records.isEmpty()) {
            return 0.0;
        }
        return records.stream()
                .filter(Objects::nonNull)
                .mapToDouble(ExpiryRecord::getTotalValue)
                .sum();
    }

    /**
     * Demonstrates PECS (Producer Extends, Consumer Super) bounded wildcards for transferring matching records.
     */
    public static void copyMatchingRecords(Collection<? extends ExpiryRecord> source,
                                          Predicate<? super ExpiryRecord> predicate,
                                          Collection<? super ExpiryRecord> destination) {
        Objects.requireNonNull(predicate, "predicate must not be null");
        Objects.requireNonNull(destination, "destination must not be null");
        if (source == null) {
            return;
        }
        source.stream()
                .filter(Objects::nonNull)
                .filter(predicate)
                .forEach(destination::add);
    }

    // =========================================================================
    // JDBC CRUD Operations & ResultSet Object Mapping
    // =========================================================================

    /**
     * CREATE / UPSERT: Validates and saves or updates a medicine batch in TiDB Cloud MySQL and local cache.
     */
    public synchronized MedicineBatch saveBatch(MedicineBatch batch) {
        DEFAULT_BATCH_VALIDATOR.validate(batch);

        try (Connection con = DBConnection.connectToMySql()) {
            if (con != null) {
                String sql = """
                    INSERT INTO medicine_batch (medicine_id, medicine_name, batch_number, manufacturing_date, expiry_date, quantity_available, selling_price, pharmacy_id, status)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON DUPLICATE KEY UPDATE
                        quantity_available = VALUES(quantity_available),
                        selling_price = VALUES(selling_price),
                        expiry_date = VALUES(expiry_date),
                        status = VALUES(status)
                """;
                try {
                    executeUpsert(con, sql, batch);
                } catch (SQLException primaryEx) {
                    String fallbackSql = """
                        INSERT INTO medicine_batch (medicine_id, medicine_name, batch_number, manufacturing_date, expiry_date, quantity, unit_price, pharmacy_id, status)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON DUPLICATE KEY UPDATE
                            quantity = VALUES(quantity),
                            unit_price = VALUES(unit_price),
                            expiry_date = VALUES(expiry_date),
                            status = VALUES(status)
                    """;
                    executeUpsert(con, fallbackSql, batch);
                }
            }
        } catch (Exception e) {
            System.err.println("[ExpiryService] Error saving batch '" + batch.getBatchNumber() + "' to TiDB Cloud: " + e.getMessage());
        }

        upsertCache(batch);
        return batch;
    }

    private void executeUpsert(Connection con, String sql, MedicineBatch batch) throws SQLException {
        try (PreparedStatement ps = con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            bindBatchParameters(ps, batch);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                if (rs.next()) {
                    batch.setBatchId(rs.getInt(1));
                }
            }
        }
    }

    private void bindBatchParameters(PreparedStatement ps, MedicineBatch batch) throws SQLException {
        String derivedStatus = LocalDate.now().isAfter(batch.getExpiryDate()) ? "EXPIRED" : "AVAILABLE";
        ps.setInt(1, batch.getMedicineId());
        ps.setString(2, batch.getMedicineName().trim());
        ps.setString(3, batch.getBatchNumber().trim());
        ps.setDate(4, java.sql.Date.valueOf(batch.getManufacturingDate()));
        ps.setDate(5, java.sql.Date.valueOf(batch.getExpiryDate()));
        ps.setInt(6, batch.getQuantity());
        ps.setDouble(7, batch.getUnitPrice());
        ps.setString(8, batch.getPharmacyId().trim());
        ps.setString(9, derivedStatus);
    }

    private void upsertCache(MedicineBatch batch) {
        if (cachedPharmacyId != null
                && !Objects.equals(cachedPharmacyId, batch.getPharmacyId())
                && !"ALL".equalsIgnoreCase(batch.getPharmacyId())) {
            return;
        }
        dbCache.removeIf(b -> b.getBatchNumber() != null
                && b.getBatchNumber().equalsIgnoreCase(batch.getBatchNumber()));
        dbCache.add(batch);
    }

    public void invalidateCache() {
        lastFetchTime = 0;
        cachedPharmacyId = null;
    }

    /**
     * READ (Collection): Fetches all medicine batches from TiDB Cloud MySQL using cursor iteration
     * and typed {@link ResultSet} mapping, falling back to cache on offline errors.
     */
    public List<MedicineBatch> fetchBatchesFromDB(String pharmacyId) {
        return fetchBatchesFromDB(pharmacyId, false);
    }

    public List<MedicineBatch> fetchBatchesFromDB(String pharmacyId, boolean forceRefresh) {
        String normalizedPharmacyId = requireNonBlank(pharmacyId, "pharmacyId");
        long now = System.currentTimeMillis();
        if (!forceRefresh
                && !dbCache.isEmpty()
                && Objects.equals(cachedPharmacyId, normalizedPharmacyId)
                && (now - lastFetchTime < CACHE_TTL_MS)) {
            return new ArrayList<>(dbCache);
        }

        List<MedicineBatch> list = new ArrayList<>();
        try (Connection con = DBConnection.connectToMySql()) {
            if (con != null) {
                String sql = """
                    SELECT mb.*, m.medicine_name AS parent_med_name, m.generic_name, m.category, m.strength, m.dosage_form
                    FROM medicine_batch mb
                    LEFT JOIN medicine m ON mb.medicine_id = m.medicine_id
                    WHERE mb.pharmacy_id = ?
                    ORDER BY mb.expiry_date ASC
                """;
                try (PreparedStatement ps = con.prepareStatement(sql)) {
                    ps.setString(1, normalizedPharmacyId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            list.add(mapResultSetToBatch(rs));
                        }
                    }
                }
                dbCache.clear();
                dbCache.addAll(list);
                cachedPharmacyId = normalizedPharmacyId;
                lastFetchTime = System.currentTimeMillis();
                return list;
            }
        } catch (Exception e) {
            System.err.println("[ExpiryService] TiDB fetch failed for '" + normalizedPharmacyId + "', using cached data: " + e.getMessage());
        }

        return dbCache.stream()
                .filter(b -> b != null && normalizedPharmacyId.equalsIgnoreCase(b.getPharmacyId()))
                .collect(Collectors.toCollection(ArrayList::new));
    }

    /**
     * READ (Single Record): Looks up a single batch by batch number via JDBC {@link ResultSet} mapping,
     * falling back to the local in-memory cache if offline.
     */
    public Optional<MedicineBatch> findBatchByNumber(String batchNumber) {
        String normalized = requireNonBlank(batchNumber, "batchNumber");
        try (Connection con = DBConnection.connectToMySql()) {
            if (con != null) {
                String sql = """
                    SELECT mb.*, m.medicine_name AS parent_med_name
                    FROM medicine_batch mb
                    LEFT JOIN medicine m ON mb.medicine_id = m.medicine_id
                    WHERE mb.batch_number = ?
                    LIMIT 1
                """;
                try (PreparedStatement ps = con.prepareStatement(sql)) {
                    ps.setString(1, normalized);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            return Optional.of(mapResultSetToBatch(rs));
                        }
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("[ExpiryService] Error finding batch '" + normalized + "': " + e.getMessage());
        }

        return dbCache.stream()
                .filter(b -> b.getBatchNumber() != null && b.getBatchNumber().equalsIgnoreCase(normalized))
                .findFirst();
    }

    /**
     * Maps the current cursor row of a JDBC {@link ResultSet} into a {@link MedicineBatch} object
     * using typed getters with column-name fallbacks for schema compatibility.
     */
    private MedicineBatch mapResultSetToBatch(ResultSet rs) throws SQLException {
        int batchId = rs.getInt("batch_id");
        int medicineId = rs.getInt("medicine_id");
        String batchNumber = rs.getString("batch_number");
        String pharmacy = rs.getString("pharmacy_id");

        int qty = Math.max(0, getFirstInt(rs, "quantity_available", "quantity", "quantity_received"));
        double price = Math.max(0.0, getFirstDouble(rs, "selling_price", "unit_price", "purchase_price"));

        LocalDate mfgDate = getFirstLocalDate(rs, "manufacturing_date");
        if (mfgDate == null) {
            mfgDate = LocalDate.now().minusMonths(6);
        }

        LocalDate expDate = getFirstLocalDate(rs, "expiry_date");
        if (expDate == null) {
            expDate = LocalDate.now().plusMonths(6);
        }

        String medName = getFirstString(rs, "parent_med_name", "medicine_name");
        if (medName == null || medName.isBlank()) {
            medName = "Medicine-" + medicineId;
        }

        return new MedicineBatch(
                batchId,
                medicineId,
                medName,
                batchNumber,
                mfgDate,
                expDate,
                qty,
                price,
                pharmacy
        );
    }

    private int getFirstInt(ResultSet rs, String... columnNames) {
        for (String col : columnNames) {
            try {
                return rs.getInt(col);
            } catch (SQLException ignored) {
                // Try next schema column alias
            }
        }
        return 0;
    }

    private double getFirstDouble(ResultSet rs, String... columnNames) {
        for (String col : columnNames) {
            try {
                return rs.getDouble(col);
            } catch (SQLException ignored) {
                // Try next schema column alias
            }
        }
        return 0.0;
    }

    private LocalDate getFirstLocalDate(ResultSet rs, String... columnNames) {
        for (String col : columnNames) {
            try {
                java.sql.Date sqlDate = rs.getDate(col);
                if (sqlDate != null) {
                    return sqlDate.toLocalDate();
                }
            } catch (SQLException ignored) {
                // Try next schema column alias
            }
        }
        return null;
    }

    private String getFirstString(ResultSet rs, String... columnNames) {
        for (String col : columnNames) {
            try {
                String value = rs.getString(col);
                if (value != null && !value.isBlank()) {
                    return value;
                }
            } catch (SQLException ignored) {
                // Try next schema column alias
            }
        }
        return null;
    }

    /**
     * UPDATE: Updates a batch's expiry date in TiDB Cloud MySQL and local cache.
     *
     * @return {@code true} if the batch was updated in cache or database
     */
    public boolean updateBatchExpiry(String batchNumber, LocalDate newDate) {
        String normalized = requireNonBlank(batchNumber, "batchNumber");
        Objects.requireNonNull(newDate, "newDate must not be null");

        boolean updatedInCache = false;
        for (MedicineBatch b : dbCache) {
            if (b.getBatchNumber() != null && b.getBatchNumber().equalsIgnoreCase(normalized)) {
                if (b.getManufacturingDate() != null && b.getManufacturingDate().isAfter(newDate)) {
                    throw new IllegalArgumentException("New expiry date cannot precede manufacturing date: " + b.getManufacturingDate());
                }
                b.setExpiryDate(newDate);
                updatedInCache = true;
            }
        }

        int rowsAffected = 0;
        try (Connection con = DBConnection.connectToMySql()) {
            if (con != null) {
                String status = LocalDate.now().isAfter(newDate) ? "EXPIRED" : "AVAILABLE";
                String sql = "UPDATE medicine_batch SET expiry_date = ?, status = ? WHERE batch_number = ?";
                try (PreparedStatement ps = con.prepareStatement(sql)) {
                    ps.setDate(1, java.sql.Date.valueOf(newDate));
                    ps.setString(2, status);
                    ps.setString(3, normalized);
                    rowsAffected = ps.executeUpdate();
                    System.out.println("[ExpiryService] Batch '" + normalized + "' expiry updated in TiDB Cloud (rows=" + rowsAffected + ").");
                }
            }
        } catch (Exception e) {
            System.err.println("[ExpiryService] Error updating batch expiry in TiDB Cloud: " + e.getMessage());
        }
        return updatedInCache || rowsAffected > 0;
    }

    /**
     * UPDATE: Adjusts available quantity for an existing batch in TiDB Cloud MySQL and local cache.
     */
    public boolean updateBatchQuantity(String batchNumber, int newQuantity) {
        String normalized = requireNonBlank(batchNumber, "batchNumber");
        if (newQuantity < 0) {
            throw new IllegalArgumentException("newQuantity cannot be negative: " + newQuantity);
        }

        boolean updatedInCache = false;
        for (MedicineBatch b : dbCache) {
            if (b.getBatchNumber() != null && b.getBatchNumber().equalsIgnoreCase(normalized)) {
                b.setQuantity(newQuantity);
                updatedInCache = true;
            }
        }

        int rowsAffected = 0;
        try (Connection con = DBConnection.connectToMySql()) {
            if (con != null) {
                String sql = "UPDATE medicine_batch SET quantity_available = ? WHERE batch_number = ?";
                try (PreparedStatement ps = con.prepareStatement(sql)) {
                    ps.setInt(1, newQuantity);
                    ps.setString(2, normalized);
                    rowsAffected = ps.executeUpdate();
                } catch (SQLException primaryEx) {
                    String fallbackSql = "UPDATE medicine_batch SET quantity = ? WHERE batch_number = ?";
                    try (PreparedStatement ps2 = con.prepareStatement(fallbackSql)) {
                        ps2.setInt(1, newQuantity);
                        ps2.setString(2, normalized);
                        rowsAffected = ps2.executeUpdate();
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("[ExpiryService] Error updating quantity for '" + normalized + "': " + e.getMessage());
        }
        return updatedInCache || rowsAffected > 0;
    }

    /**
     * DELETE: Quarantines and deletes an expired medicine batch from cache and TiDB Cloud MySQL.
     *
     * @return {@code true} if removed from cache or database
     */
    public boolean disposeBatch(String batchNumber) {
        String normalized = requireNonBlank(batchNumber, "batchNumber");
        boolean removedFromCache = dbCache.removeIf(
                b -> b.getBatchNumber() != null && b.getBatchNumber().equalsIgnoreCase(normalized));
        notifiedBatchKeys.removeIf(key -> key.contains(":" + normalized + ":"));

        int rowsDeleted = 0;
        try (Connection con = DBConnection.connectToMySql()) {
            if (con != null) {
                String sql = "DELETE FROM medicine_batch WHERE batch_number = ?";
                try (PreparedStatement ps = con.prepareStatement(sql)) {
                    ps.setString(1, normalized);
                    rowsDeleted = ps.executeUpdate();
                    System.out.println("[ExpiryService] Batch '" + normalized + "' deleted from TiDB Cloud (rows=" + rowsDeleted + ").");
                }
            }
        } catch (Exception e) {
            System.err.println("[ExpiryService] Error disposing batch in TiDB Cloud: " + e.getMessage());
        }
        return removedFromCache || rowsDeleted > 0;
    }

    // =========================================================================
    // Stream API Pipelines, Laziness, Intermediate Operations & Notifications
    // =========================================================================

    /**
     * Builds a lazy {@link Stream} pipeline transforming {@link MedicineBatch} objects into
     * sorted {@link ExpiryRecord} items filtered by the given {@link Predicate}.
     * Intermediate operations ({@code map}, {@code filter}, {@code sorted}) do not execute until
     * a terminal operation is invoked by the caller.
     */
    public Stream<ExpiryRecord> openExpiryRecordStream(Collection<MedicineBatch> batches,
                                                       ExpiryStatusClassifier classifier,
                                                       Predicate<? super ExpiryRecord> predicate) {
        if (batches == null || batches.isEmpty()) {
            return Stream.empty();
        }
        LocalDate today = LocalDate.now();
        ExpiryStatusClassifier effectiveClassifier = classifier != null ? classifier : DEFAULT_CLASSIFIER;
        Predicate<? super ExpiryRecord> effectivePredicate = predicate != null ? predicate : r -> true;

        return batches.stream()
                .filter(Objects::nonNull)
                .map(batch -> toExpiryRecord(batch, today, effectiveClassifier))
                .filter(effectivePredicate)
                .sorted(Comparator.comparingLong(ExpiryRecord::getDaysRemaining)
                        .thenComparing(ExpiryRecord::getBatchNumber, Comparator.nullsLast(String::compareToIgnoreCase)));
    }

    private ExpiryRecord toExpiryRecord(MedicineBatch batch, LocalDate referenceDate, ExpiryStatusClassifier classifier) {
        LocalDate expiry = batch.getExpiryDate() != null ? batch.getExpiryDate() : referenceDate;
        long days = ChronoUnit.DAYS.between(referenceDate, expiry);
        ExpiryRecord.ExpiryStatus status = classifier.classify(days);

        return new ExpiryRecord(
                "EXP-" + batch.getBatchNumber(),
                batch.getBatchId(),
                batch.getMedicineName(),
                batch.getBatchNumber(),
                expiry,
                days,
                Math.max(0, batch.getQuantity()),
                Math.max(0.0, batch.getUnitPrice()),
                batch.getPharmacyId(),
                status
        );
    }

    private List<ExpiryRecord> mapAndSortRecords(Collection<MedicineBatch> batches,
                                                 ExpiryStatusClassifier classifier,
                                                 Predicate<? super ExpiryRecord> filter) {
        return openExpiryRecordStream(batches, classifier, filter)
                .collect(Collectors.toCollection(ArrayList::new));
    }

    /**
     * Checks all medicine batches for expiration status by querying fresh DB data (with cache fallback),
     * filters urgent batches via Stream pipeline, and dispatches threshold notifications via {@link Consumer}.
     */
    public synchronized List<ExpiryRecord> checkAndProcessExpiries(String pharmacyId) {
        return checkAndProcessExpiries(pharmacyId, true);
    }

    public synchronized List<ExpiryRecord> checkAndProcessExpiries(String pharmacyId, boolean forceRefresh) {
        List<MedicineBatch> batches = fetchBatchesFromDB(pharmacyId, forceRefresh);
        List<ExpiryRecord> urgentRecords = mapAndSortRecords(batches, DEFAULT_CLASSIFIER, ExpiryRecord::isUrgent);

        Consumer<ExpiryRecord> notifier = this::triggerNotificationIfNew;
        urgentRecords.forEach(notifier);
        return urgentRecords;
    }

    private void triggerNotificationIfNew(ExpiryRecord record) {
        String key = record.getPharmacyId() + ":" + record.getBatchNumber() + ":" + record.getStatus();
        if (notifiedBatchKeys.add(key)) {
            String title;
            String message;
            Notification.Priority priority;
            Notification.NotificationType type;


            if (record.getStatus() == ExpiryRecord.ExpiryStatus.EXPIRED) {
                title = "EXPIRED BATCH: " + record.getMedicineName();
                message = String.format("Batch %s expired %d days ago (%d units). Immediately quarantine or dispose.",
                        record.getBatchNumber(), Math.abs(record.getDaysRemaining()), record.getQuantity());
                priority = Notification.Priority.HIGH;
                type = Notification.NotificationType.BATCH_EXPIRED;
            } else if (record.getStatus() == ExpiryRecord.ExpiryStatus.CRITICAL) {
                title = "CRITICAL EXPIRY: " + record.getMedicineName();
                message = String.format("Batch %s expires in only %d days (%d units). Prioritize exchange or dispatch.",
                        record.getBatchNumber(), record.getDaysRemaining(), record.getQuantity());
                priority = Notification.Priority.HIGH;
                type = Notification.NotificationType.EXPIRY_WARNING;
            } else {
                title = "Near-Expiry Alert: " + record.getMedicineName();
                message = String.format("Batch %s expires on %s (%d days remaining).",
                        record.getBatchNumber(), record.getFormattedExpiryDate(), record.getDaysRemaining());
                priority = Notification.Priority.NORMAL;
                type = Notification.NotificationType.EXPIRY_WARNING;
            }

            if (notificationService != null) {
                notificationService.createNotification(record.getPharmacyId(), title, message, type, priority);
            }
        }
    }

    public List<ExpiryRecord> getAllExpiryRecords(String pharmacyId) {
        List<MedicineBatch> batches = fetchBatchesFromDB(pharmacyId);
        return mapAndSortRecords(batches, DEFAULT_CLASSIFIER, r -> true);
    }

    public boolean hasCachedBatches() {
        return !dbCache.isEmpty();
    }

    /**
     * Instantaneous memory-only read without touching network or DB.
     */
    public List<ExpiryRecord> getCachedExpiryRecordsOnly(String pharmacyId) {
        if (pharmacyId == null || pharmacyId.isBlank()) {
            return new ArrayList<>();
        }
        String normalized = pharmacyId.trim();
        if (cachedPharmacyId != null && !Objects.equals(cachedPharmacyId, normalized)) {
            return new ArrayList<>();
        }
        List<MedicineBatch> matching = dbCache.stream()
                .filter(b -> b != null && normalized.equalsIgnoreCase(b.getPharmacyId()))
                .toList();
        return mapAndSortRecords(matching, DEFAULT_CLASSIFIER, r -> true);
    }

    public List<ExpiryRecord> filterCachedRecords(String pharmacyId, String query, String statusFilter) {
        return filterRecordList(getCachedExpiryRecordsOnly(pharmacyId), query, statusFilter);
    }

    public List<ExpiryRecord> filterRecords(String pharmacyId, String query, String statusFilter) {
        return filterRecordList(getAllExpiryRecords(pharmacyId), query, statusFilter);
    }

    private List<ExpiryRecord> filterRecordList(List<ExpiryRecord> records, String query, String statusFilter) {
        Predicate<ExpiryRecord> predicate = buildFilterPredicate(query, statusFilter);
        return records.stream()
                .filter(predicate)
                .toList();
    }

    private Predicate<ExpiryRecord> buildFilterPredicate(String query, String statusFilter) {
        String q = query != null ? query.trim().toLowerCase() : "";
        return r -> {
            String med = r.getMedicineName() != null ? r.getMedicineName().toLowerCase() : "";
            String batch = r.getBatchNumber() != null ? r.getBatchNumber().toLowerCase() : "";
            boolean matchesQuery = q.isEmpty() || med.contains(q) || batch.contains(q);
            boolean matchesStatus = statusFilter == null
                    || "ALL".equalsIgnoreCase(statusFilter)
                    || (r.getStatus() != null && r.getStatus().name().equalsIgnoreCase(statusFilter));
            return matchesQuery && matchesStatus;
        };
    }

    /**
     * Returns sorted distinct medicine names tracked for a pharmacy using Stream {@code map}, {@code filter},
     * {@code distinct}, and {@code sorted}.
     */
    public List<String> getDistinctMedicineNames(String pharmacyId) {
        return getAllExpiryRecords(pharmacyId).stream()
                .map(ExpiryRecord::getMedicineName)
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(name -> !name.isEmpty())
                .distinct()
                .sorted(String::compareToIgnoreCase)
                .toList();
    }

    /**
     * Returns the top {@code limit} urgent batches sorted by days remaining using Stream {@code filter},
     * {@code sorted}, and {@code limit}.
     */
    public List<ExpiryRecord> getTopUrgentRecords(String pharmacyId, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        return openExpiryRecordStream(fetchBatchesFromDB(pharmacyId), DEFAULT_CLASSIFIER, ExpiryRecord::isUrgent)
                .limit(limit)
                .toList();
    }

    /**
     * Paginates filtered expiry records using Stream {@code skip} and {@code limit} wrapped in {@link PagedResult}.
     */
    public PagedResult<ExpiryRecord> getExpiryRecordsPage(String pharmacyId, String query, String statusFilter,
                                                          int pageIndex, int pageSize) {
        if (pageIndex < 0) {
            throw new IllegalArgumentException("pageIndex must be >= 0");
        }
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize must be > 0");
        }
        Predicate<ExpiryRecord> predicate = buildFilterPredicate(query, statusFilter);
        List<ExpiryRecord> matching = openExpiryRecordStream(fetchBatchesFromDB(pharmacyId), DEFAULT_CLASSIFIER, predicate)
                .toList();

        List<ExpiryRecord> pageItems = matching.stream()
                .skip((long) pageIndex * pageSize)
                .limit(pageSize)
                .toList();

        return new PagedResult<>(pageItems, pageIndex, pageSize, matching.size());
    }

    /**
     * Generates a Stream-based summary report of inventory expiry health and valuation.
     */
    public ExpirySummary generateStreamSummary(String pharmacyId) {
        List<ExpiryRecord> records = getAllExpiryRecords(pharmacyId);
        int totalUnits = records.stream().mapToInt(ExpiryRecord::getQuantity).sum();
        double totalValue = sumRecordValues(records);
        double urgentAtRiskValue = sumRecordValues(filterUrgentOnly(records));
        List<String> distinctMedicines = records.stream()
                .map(ExpiryRecord::getMedicineName)
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .distinct()
                .sorted(String::compareToIgnoreCase)
                .toList();

        Map<ExpiryRecord.ExpiryStatus, Long> counts = records.stream()
                .filter(r -> r.getStatus() != null)
                .collect(Collectors.groupingBy(
                        ExpiryRecord::getStatus,
                        () -> new EnumMap<>(ExpiryRecord.ExpiryStatus.class),
                        Collectors.counting()
                ));

        return new ExpirySummary(records.size(), totalUnits, totalValue, urgentAtRiskValue, distinctMedicines, counts);
    }

    // =========================================================================
    // File I/O: Character Streams (CSV), Byte Streams, and StreamTokenizer
    // =========================================================================

    /**
     * Exports tracked {@link ExpiryRecord} entries to a CSV file using {@link FileWriter} (character stream).
     *
     * @return number of exported records
     */
    public int exportExpiryRecordsToCsv(String pharmacyId, Path outputFile) throws IOException {
        Objects.requireNonNull(outputFile, "outputFile must not be null");
        if (outputFile.getParent() != null) {
            Files.createDirectories(outputFile.getParent());
        }

        List<ExpiryRecord> records = getAllExpiryRecords(pharmacyId);
        try (BufferedWriter writer = new BufferedWriter(new FileWriter(outputFile.toFile(), StandardCharsets.UTF_8))) {
            writer.write("batch_number,medicine_id,medicine_name,expiry_date,days_remaining,quantity,unit_price,total_value,pharmacy_id,status");
            writer.newLine();

            for (ExpiryRecord r : records) {
                MedicineBatch cachedBatch = findBatchInCache(r.getBatchNumber());
                int medId = cachedBatch != null ? cachedBatch.getMedicineId() : 0;
                String line = String.join(",",
                        escapeCsv(r.getBatchNumber()),
                        String.valueOf(medId),
                        escapeCsv(r.getMedicineName()),
                        r.getExpiryDate() != null ? r.getExpiryDate().toString() : "",
                        String.valueOf(r.getDaysRemaining()),
                        String.valueOf(r.getQuantity()),
                        String.format(java.util.Locale.US, "%.2f", r.getUnitPrice()),
                        String.format(java.util.Locale.US, "%.2f", r.getTotalValue()),
                        escapeCsv(r.getPharmacyId()),
                        r.getStatus() != null ? r.getStatus().name() : ""
                );
                writer.write(line);
                writer.newLine();
            }
        }
        return records.size();
    }

    /**
     * Imports and validates medicine batches from a CSV file using {@link FileReader} (character stream).
     * Expected columns: {@code batch_number,medicine_id,medicine_name,manufacturing_date,expiry_date,quantity,unit_price,pharmacy_id}
     * (also accepts exported 10-column CSV rows by defaulting {@code manufacturing_date}).
     */
    public FileOperationResult<MedicineBatch> importBatchesFromCsv(Path inputFile) throws IOException {
        Objects.requireNonNull(inputFile, "inputFile must not be null");
        if (!Files.exists(inputFile) || !Files.isRegularFile(inputFile)) {
            throw new IOException("CSV file does not exist: " + inputFile);
        }

        List<MedicineBatch> imported = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        int lineNumber = 0;

        try (BufferedReader reader = new BufferedReader(new FileReader(inputFile.toFile(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                if (lineNumber == 1 && trimmed.toLowerCase().startsWith("batch_number")) {
                    continue; // Skip header row
                }

                try {
                    MedicineBatch batch = parseCsvRow(trimmed);
                    DEFAULT_BATCH_VALIDATOR.validate(batch);
                    saveBatch(batch);
                    imported.add(batch);
                } catch (Exception ex) {
                    errors.add("Line " + lineNumber + ": " + ex.getMessage());
                }
            }
        }

        return new FileOperationResult<>(imported, errors, imported.size());
    }

    private MedicineBatch parseCsvRow(String line) {
        List<String> cols = splitCsvLine(line);
        if (cols.size() < 8) {
            throw new IllegalArgumentException("Expected at least 8 CSV columns, found " + cols.size());
        }

        String batchNumber = cols.get(0);
        int medicineId = parseIntField(cols.get(1), "medicine_id");
        String medicineName = cols.get(2);

        // Support both 8-col import schema and 10-col exported CSV schema
        if (cols.size() >= 10) {
            LocalDate expiryDate = parseDateField(cols.get(3), "expiry_date");
            int quantity = parseIntField(cols.get(5), "quantity");
            double unitPrice = parseDoubleField(cols.get(6), "unit_price");
            String pharmacyId = cols.get(8);
            LocalDate mfgDate = expiryDate.minusMonths(6);
            return new MedicineBatch(0, medicineId, medicineName, batchNumber, mfgDate, expiryDate, quantity, unitPrice, pharmacyId);
        }

        LocalDate mfgDate = parseDateField(cols.get(3), "manufacturing_date");
        LocalDate expiryDate = parseDateField(cols.get(4), "expiry_date");
        int quantity = parseIntField(cols.get(5), "quantity");
        double unitPrice = parseDoubleField(cols.get(6), "unit_price");
        String pharmacyId = cols.get(7);

        return new MedicineBatch(0, medicineId, medicineName, batchNumber, mfgDate, expiryDate, quantity, unitPrice, pharmacyId);
    }

    /**
     * Writes a binary expiry snapshot using {@link FileOutputStream} (byte stream) wrapped in {@link DataOutputStream}.
     */
    public int exportExpirySnapshotBytes(String pharmacyId, Path outputFile) throws IOException {
        Objects.requireNonNull(outputFile, "outputFile must not be null");
        if (outputFile.getParent() != null) {
            Files.createDirectories(outputFile.getParent());
        }

        List<ExpiryRecord> records = getAllExpiryRecords(pharmacyId);
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(outputFile.toFile())))) {
            out.writeInt(SNAPSHOT_MAGIC);
            out.writeInt(SNAPSHOT_VERSION);
            out.writeInt(records.size());

            for (ExpiryRecord r : records) {
                out.writeUTF(r.getRecordId() != null ? r.getRecordId() : "");
                out.writeInt(r.getBatchId());
                out.writeUTF(r.getMedicineName() != null ? r.getMedicineName() : "");
                out.writeUTF(r.getBatchNumber() != null ? r.getBatchNumber() : "");
                out.writeUTF(r.getExpiryDate() != null ? r.getExpiryDate().toString() : "");
                out.writeLong(r.getDaysRemaining());
                out.writeInt(r.getQuantity());
                out.writeDouble(r.getUnitPrice());
                out.writeUTF(r.getPharmacyId() != null ? r.getPharmacyId() : "");
                out.writeUTF(r.getStatus() != null ? r.getStatus().name() : ExpiryRecord.ExpiryStatus.SAFE.name());
            }
        }
        return records.size();
    }

    /**
     * Reads and validates a binary expiry snapshot using {@link FileInputStream} (byte stream) wrapped in {@link DataInputStream}.
     */
    public List<ExpiryRecord> importExpirySnapshotBytes(Path inputFile) throws IOException {
        Objects.requireNonNull(inputFile, "inputFile must not be null");
        if (!Files.exists(inputFile) || !Files.isRegularFile(inputFile)) {
            throw new IOException("Snapshot file does not exist: " + inputFile);
        }

        List<ExpiryRecord> records = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(inputFile.toFile())))) {
            int magic = in.readInt();
            if (magic != SNAPSHOT_MAGIC) {
                throw new IOException("Invalid expiry snapshot header.");
            }
            int version = in.readInt();
            if (version != SNAPSHOT_VERSION) {
                throw new IOException("Unsupported snapshot version: " + version);
            }
            int count = in.readInt();
            if (count < 0 || count > 100_000) {
                throw new IOException("Invalid record count in snapshot: " + count);
            }

            for (int i = 0; i < count; i++) {
                String recordId = in.readUTF();
                int batchId = in.readInt();
                String medicineName = in.readUTF();
                String batchNumber = in.readUTF();
                String expiryStr = in.readUTF();
                long daysRemaining = in.readLong();
                int quantity = in.readInt();
                double unitPrice = in.readDouble();
                String pharmacyId = in.readUTF();
                String statusStr = in.readUTF();

                LocalDate expiryDate = expiryStr.isBlank() ? LocalDate.now() : LocalDate.parse(expiryStr);
                ExpiryRecord.ExpiryStatus status = ExpiryRecord.ExpiryStatus.valueOf(statusStr);
                ExpiryRecord record = new ExpiryRecord(
                        recordId, batchId, medicineName, batchNumber,
                        expiryDate, daysRemaining, quantity, unitPrice, pharmacyId, status
                );
                record.validate();
                records.add(record);
            }
        }
        return records;
    }

    /**
     * Imports batch definitions from a structured whitespace/quote-delimited text file using {@link StreamTokenizer}.
     * Line format: {@code medicineId "Medicine Name" "BATCH-NO" "YYYY-MM-DD" "YYYY-MM-DD" quantity unitPrice "PHARM-001"}
     * Lines starting with {@code #} are treated as comments.
     */
    public FileOperationResult<MedicineBatch> importBatchesFromTokenFile(Path tokenFile) throws IOException {
        Objects.requireNonNull(tokenFile, "tokenFile must not be null");
        if (!Files.exists(tokenFile) || !Files.isRegularFile(tokenFile)) {
            throw new IOException("Token file does not exist: " + tokenFile);
        }

        List<MedicineBatch> imported = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        try (BufferedReader reader = new BufferedReader(new FileReader(tokenFile.toFile(), StandardCharsets.UTF_8))) {
            StreamTokenizer tokenizer = new StreamTokenizer(reader);
            tokenizer.resetSyntax();
            tokenizer.wordChars('a', 'z');
            tokenizer.wordChars('A', 'Z');
            tokenizer.wordChars('0', '9');
            tokenizer.wordChars('_', '_');
            tokenizer.wordChars('-', '-');
            tokenizer.whitespaceChars(0, ' ');
            tokenizer.quoteChar('"');
            tokenizer.commentChar('#');
            tokenizer.eolIsSignificant(true);
            tokenizer.parseNumbers();

            List<Object> currentLineTokens = new ArrayList<>();
            int tokenType;
            while ((tokenType = tokenizer.nextToken()) != StreamTokenizer.TT_EOF) {
                if (tokenType == StreamTokenizer.TT_EOL) {
                    if (!currentLineTokens.isEmpty()) {
                        processTokenLine(currentLineTokens, tokenizer.lineno() - 1, imported, errors);
                        currentLineTokens.clear();
                    }
                } else if (tokenType == StreamTokenizer.TT_NUMBER) {
                    currentLineTokens.add(tokenizer.nval);
                } else if (tokenType == StreamTokenizer.TT_WORD || tokenType == '"') {
                    currentLineTokens.add(tokenizer.sval);
                }
            }
            if (!currentLineTokens.isEmpty()) {
                processTokenLine(currentLineTokens, tokenizer.lineno(), imported, errors);
            }
        }

        return new FileOperationResult<>(imported, errors, imported.size());
    }

    private void processTokenLine(List<Object> tokens, int lineNo,
                                  List<MedicineBatch> imported, List<String> errors) {
        try {
            if (tokens.size() != 8) {
                throw new IllegalArgumentException("Expected 8 tokens, got " + tokens.size());
            }
            int medicineId = toIntToken(tokens.get(0), "medicineId");
            String medicineName = toStringToken(tokens.get(1), "medicineName");
            String batchNumber = toStringToken(tokens.get(2), "batchNumber");
            LocalDate mfgDate = parseDateField(toStringToken(tokens.get(3), "manufacturingDate"), "manufacturingDate");
            LocalDate expDate = parseDateField(toStringToken(tokens.get(4), "expiryDate"), "expiryDate");
            int quantity = toIntToken(tokens.get(5), "quantity");
            double unitPrice = toDoubleToken(tokens.get(6), "unitPrice");
            String pharmacyId = toStringToken(tokens.get(7), "pharmacyId");

            MedicineBatch batch = new MedicineBatch(
                    0, medicineId, medicineName, batchNumber, mfgDate, expDate, quantity, unitPrice, pharmacyId
            );
            DEFAULT_BATCH_VALIDATOR.validate(batch);
            saveBatch(batch);
            imported.add(batch);
        } catch (Exception ex) {
            errors.add("Line " + lineNo + ": " + ex.getMessage());
        }
    }

    private MedicineBatch findBatchInCache(String batchNumber) {
        if (batchNumber == null) return null;
        return dbCache.stream()
                .filter(b -> batchNumber.equalsIgnoreCase(b.getBatchNumber()))
                .findFirst()
                .orElse(null);
    }

    private static int toIntToken(Object token, String field) {
        if (token instanceof Number n) {
            return n.intValue();
        }
        return parseIntField(String.valueOf(token), field);
    }

    private static double toDoubleToken(Object token, String field) {
        if (token instanceof Number n) {
            return n.doubleValue();
        }
        return parseDoubleField(String.valueOf(token), field);
    }

    private static String toStringToken(Object token, String field) {
        if (token == null) {
            throw new IllegalArgumentException(field + " is missing");
        }
        return String.valueOf(token).trim();
    }

    private static int parseIntField(String raw, String field) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for " + field + ": '" + raw + "'");
        }
    }

    private static double parseDoubleField(String raw, String field) {
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid decimal for " + field + ": '" + raw + "'");
        }
    }

    private static LocalDate parseDateField(String raw, String field) {
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid ISO date (YYYY-MM-DD) for " + field + ": '" + raw + "'");
        }
    }

    private static String escapeCsv(String value) {
        if (value == null) return "";
        if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    private static List<String> splitCsvLine(String line) {
        List<String> fields = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;

        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (inQuotes && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    current.append('"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
            } else if (ch == ',' && !inQuotes) {
                fields.add(current.toString().trim());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        fields.add(current.toString().trim());
        return fields;
    }
}
