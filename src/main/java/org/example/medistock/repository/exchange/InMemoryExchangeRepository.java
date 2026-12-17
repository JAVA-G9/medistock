package org.example.medistock.repository.exchange;

import org.example.medistock.model.ExchangeListing;
import org.example.medistock.model.ExchangeRequest;
import org.example.medistock.model.StockTransfer;
import org.example.medistock.util.DBConnection;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Dual-tier implementation of ExchangeRepository:
 * 1. In-memory HashMap collections protected by synchronized methods for instant UI response (Unit 2 / Unit 3).
 * 2. JDBC MySQL/TiDB Cloud persistence with startup hydration (SELECT) and write-through sync (Unit 4 / Labs 10–16).
 * Owned by Member 3 (Stock Exchange & Requests).
 */
public class InMemoryExchangeRepository implements ExchangeRepository {

    // Standard Java Collections Framework (Unit 2 / Lab 1)
    private final Map<String, ExchangeListing> listings = new HashMap<>();
    private final Map<String, ExchangeRequest> requests = new HashMap<>();
    private final Map<String, StockTransfer> transfers = new HashMap<>();
    private final boolean dbPersistenceEnabled;

    public InMemoryExchangeRepository() {
        this(true);
    }

    /**
     * Allows unit tests to run isolated in-memory without touching live MySQL tables.
     */
    public InMemoryExchangeRepository(boolean dbPersistenceEnabled) {
        this.dbPersistenceEnabled = dbPersistenceEnabled;
        if (dbPersistenceEnabled) {
            initDatabaseAndLoad();
        }
    }

    /**
     * Creates database tables if missing and loads existing persisted listings, requests,
     * and transfers from MySQL into the in-memory maps on startup.
     */
    private synchronized void initDatabaseAndLoad() {
        try (Connection con = DBConnection.connectToMySql()) {
            if (con != null) {
                try (Statement stmt = con.createStatement()) {
                    // 1. exchange_listing table
                    stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS exchange_listing (
                            listing_id VARCHAR(50) PRIMARY KEY,
                            seller_pharmacy_id VARCHAR(50) NOT NULL,
                            seller_pharmacy_name VARCHAR(255) NOT NULL,
                            medicine_name VARCHAR(255) NOT NULL,
                            batch_number VARCHAR(100) NOT NULL,
                            expiry_date DATE NOT NULL,
                            total_quantity INT NOT NULL,
                            reserved_quantity INT NOT NULL DEFAULT 0,
                            unit_price DECIMAL(10,2) NOT NULL,
                            notes TEXT,
                            status VARCHAR(50) NOT NULL DEFAULT 'AVAILABLE',
                            created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                        )
                    """);

                    // 2. exchange_request table
                    stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS exchange_request (
                            request_id VARCHAR(50) PRIMARY KEY,
                            listing_id VARCHAR(50) NOT NULL,
                            requester_pharmacy_id VARCHAR(50) NOT NULL,
                            requester_pharmacy_name VARCHAR(255) NOT NULL,
                            seller_pharmacy_id VARCHAR(50) NOT NULL,
                            medicine_name VARCHAR(255) NOT NULL,
                            requested_quantity INT NOT NULL,
                            offered_price DECIMAL(10,2) NOT NULL,
                            request_message TEXT,
                            status VARCHAR(50) NOT NULL DEFAULT 'PENDING',
                            created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                        )
                    """);

                    // 3. stock_transfer table
                    stmt.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS stock_transfer (
                            transfer_id VARCHAR(50) PRIMARY KEY,
                            request_id VARCHAR(50) NOT NULL,
                            listing_id VARCHAR(50) NOT NULL,
                            source_pharmacy_id VARCHAR(50) NOT NULL,
                            source_pharmacy_name VARCHAR(255) NOT NULL,
                            destination_pharmacy_id VARCHAR(50) NOT NULL,
                            destination_pharmacy_name VARCHAR(255) NOT NULL,
                            medicine_name VARCHAR(255) NOT NULL,
                            batch_number VARCHAR(100) NOT NULL,
                            quantity INT NOT NULL,
                            total_price DECIMAL(10,2) NOT NULL,
                            status VARCHAR(50) NOT NULL DEFAULT 'INITIATED',
                            tracking_number VARCHAR(100),
                            created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                        )
                    """);
                    System.out.println("[ExchangeRepository] MySQL tables (exchange_listing, exchange_request, stock_transfer) verified/initialized.");
                }

                loadAllFromDatabase(con);
            }
        } catch (Exception e) {
            System.err.println("[ExchangeRepository] DB initialization/load note: " + e.getMessage());
        }
    }

    private void loadAllFromDatabase(Connection con) throws SQLException {
        String listingQuery = "SELECT listing_id, seller_pharmacy_id, seller_pharmacy_name, medicine_name, batch_number, expiry_date, total_quantity, reserved_quantity, unit_price, notes, status, created_at FROM exchange_listing";
        try (Statement stmt = con.createStatement(); ResultSet rs = stmt.executeQuery(listingQuery)) {
            while (rs.next()) {
                java.sql.Date expSql = rs.getDate("expiry_date");
                LocalDate expiryDate = expSql != null ? expSql.toLocalDate() : LocalDate.now().plusMonths(3);
                ExchangeListing listing = new ExchangeListing(
                        rs.getString("listing_id"),
                        rs.getString("seller_pharmacy_id"),
                        rs.getString("seller_pharmacy_name"),
                        rs.getString("medicine_name"),
                        rs.getString("batch_number"),
                        expiryDate,
                        rs.getInt("total_quantity"),
                        rs.getDouble("unit_price"),
                        rs.getString("notes")
                );
                listing.setReservedQuantity(rs.getInt("reserved_quantity"));
                listing.setStatus(parseEnum(ExchangeListing.ListingStatus.class, rs.getString("status"), ExchangeListing.ListingStatus.AVAILABLE));
                listing.setCreatedAt(toLocalDateTime(rs.getTimestamp("created_at")));
                listings.put(listing.getListingId(), listing);
            }
        }

        String requestQuery = "SELECT request_id, listing_id, requester_pharmacy_id, requester_pharmacy_name, seller_pharmacy_id, medicine_name, requested_quantity, offered_price, request_message, status, created_at FROM exchange_request";
        try (Statement stmt = con.createStatement(); ResultSet rs = stmt.executeQuery(requestQuery)) {
            while (rs.next()) {
                ExchangeRequest req = new ExchangeRequest(
                        rs.getString("request_id"),
                        rs.getString("listing_id"),
                        rs.getString("requester_pharmacy_id"),
                        rs.getString("requester_pharmacy_name"),
                        rs.getString("seller_pharmacy_id"),
                        rs.getString("medicine_name"),
                        rs.getInt("requested_quantity"),
                        rs.getDouble("offered_price"),
                        rs.getString("request_message")
                );
                req.setStatus(parseEnum(ExchangeRequest.RequestStatus.class, rs.getString("status"), ExchangeRequest.RequestStatus.PENDING));
                req.setCreatedAt(toLocalDateTime(rs.getTimestamp("created_at")));
                requests.put(req.getRequestId(), req);
            }
        }

        String transferQuery = "SELECT transfer_id, request_id, listing_id, source_pharmacy_id, source_pharmacy_name, destination_pharmacy_id, destination_pharmacy_name, medicine_name, batch_number, quantity, total_price, status, tracking_number, created_at FROM stock_transfer";
        try (Statement stmt = con.createStatement(); ResultSet rs = stmt.executeQuery(transferQuery)) {
            while (rs.next()) {
                StockTransfer trf = new StockTransfer(
                        rs.getString("transfer_id"),
                        rs.getString("request_id"),
                        rs.getString("listing_id"),
                        rs.getString("source_pharmacy_id"),
                        rs.getString("source_pharmacy_name"),
                        rs.getString("destination_pharmacy_id"),
                        rs.getString("destination_pharmacy_name"),
                        rs.getString("medicine_name"),
                        rs.getString("batch_number"),
                        rs.getInt("quantity"),
                        rs.getDouble("total_price")
                );
                trf.setStatus(parseEnum(StockTransfer.TransferStatus.class, rs.getString("status"), StockTransfer.TransferStatus.INITIATED));
                String tracking = rs.getString("tracking_number");
                if (tracking != null && !tracking.isBlank()) {
                    trf.setTrackingNumber(tracking);
                }
                trf.setCreatedAt(toLocalDateTime(rs.getTimestamp("created_at")));
                transfers.put(trf.getTransferId(), trf);
            }
        }

        System.out.printf("[ExchangeRepository] Loaded from MySQL -> %d listing(s), %d request(s), %d transfer(s).%n",
                listings.size(), requests.size(), transfers.size());
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> enumType, String raw, E fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Enum.valueOf(enumType, raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }

    private static LocalDateTime toLocalDateTime(Timestamp ts) {
        return ts != null ? ts.toLocalDateTime() : LocalDateTime.now();
    }

    // --- Listing Operations ---
    @Override
    public synchronized void saveListing(ExchangeListing listing) {
        if (listing != null && listing.getListingId() != null) {
            listings.put(listing.getListingId(), listing);
            if (dbPersistenceEnabled) {
                new Thread(() -> persistListingToDb(listing), "DbListingSave-Worker").start();
            }
        }
    }

    @Override
    public synchronized void updateListing(ExchangeListing listing) {
        if (listing != null && listing.getListingId() != null) {
            listings.put(listing.getListingId(), listing);
            if (dbPersistenceEnabled) {
                new Thread(() -> persistListingToDb(listing), "DbListingUpdate-Worker").start();
            }
        }
    }

    private void persistListingToDb(ExchangeListing l) {
        try (Connection con = DBConnection.connectToMySql()) {
            if (con != null) {
                upsertListingStatement(con, l);
            }
        } catch (Exception e) {
            System.err.println("[ExchangeRepository] DB saveListing notice: " + e.getMessage());
        }
    }

    private void upsertListingStatement(Connection con, ExchangeListing l) throws SQLException {
        String sql = """
            INSERT INTO exchange_listing (listing_id, seller_pharmacy_id, seller_pharmacy_name, medicine_name, batch_number, expiry_date, total_quantity, reserved_quantity, unit_price, notes, status)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE
                total_quantity = VALUES(total_quantity),
                reserved_quantity = VALUES(reserved_quantity),
                status = VALUES(status)
        """;
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setString(1, l.getListingId());
            ps.setString(2, l.getSellerPharmacyId());
            ps.setString(3, l.getSellerPharmacyName());
            ps.setString(4, l.getMedicineName());
            ps.setString(5, l.getBatchNumber());
            ps.setDate(6, java.sql.Date.valueOf(l.getExpiryDate()));
            ps.setInt(7, l.getTotalQuantity());
            ps.setInt(8, l.getReservedQuantity());
            ps.setDouble(9, l.getUnitPrice());
            ps.setString(10, l.getNotes());
            ps.setString(11, l.getStatus().name());
            ps.executeUpdate();
        }
    }

    @Override
    public synchronized ExchangeListing findListingById(String listingId) {
        return listings.get(listingId);
    }

    @Override
    public synchronized List<ExchangeListing> findAllListings() {
        return listings.values().stream()
                .sorted()
                .toList();
    }

    @Override
    public synchronized List<ExchangeListing> findActiveListings() {
        return listings.values().stream()
                .filter(l -> l.getStatus() == ExchangeListing.ListingStatus.AVAILABLE && l.getAvailableQuantity() > 0)
                .sorted()
                .toList();
    }

    @Override
    public synchronized List<ExchangeListing> findListingsByPharmacy(String pharmacyId) {
        return listings.values().stream()
                .filter(l -> l.getSellerPharmacyId().equalsIgnoreCase(pharmacyId))
                .sorted()
                .toList();
    }

    @Override
    public synchronized List<ExchangeListing> searchListings(String query) {
        if (query == null || query.trim().isEmpty()) {
            return findActiveListings();
        }
        String lower = query.trim().toLowerCase();
        return listings.values().stream()
                .filter(l -> l.getStatus() == ExchangeListing.ListingStatus.AVAILABLE)
                .filter(l -> (l.getMedicineName() != null && l.getMedicineName().toLowerCase().contains(lower))
                        || (l.getBatchNumber() != null && l.getBatchNumber().toLowerCase().contains(lower))
                        || (l.getSellerPharmacyName() != null && l.getSellerPharmacyName().toLowerCase().contains(lower)))
                .sorted()
                .toList();
    }

    // --- Request Operations ---
    @Override
    public synchronized void saveRequest(ExchangeRequest request) {
        if (request != null && request.getRequestId() != null) {
            requests.put(request.getRequestId(), request);
            if (dbPersistenceEnabled) {
                new Thread(() -> persistRequestToDb(request), "DbRequestSave-Worker").start();
            }
        }
    }

    @Override
    public synchronized void updateRequest(ExchangeRequest request) {
        if (request != null && request.getRequestId() != null) {
            requests.put(request.getRequestId(), request);
            if (dbPersistenceEnabled) {
                new Thread(() -> persistRequestToDb(request), "DbRequestUpdate-Worker").start();
            }
        }
    }

    private void persistRequestToDb(ExchangeRequest r) {
        try (Connection con = DBConnection.connectToMySql()) {
            if (con != null) {
                upsertRequestStatement(con, r);
            }
        } catch (Exception e) {
            System.err.println("[ExchangeRepository] DB saveRequest notice: " + e.getMessage());
        }
    }

    private void upsertRequestStatement(Connection con, ExchangeRequest r) throws SQLException {
        String sql = """
            INSERT INTO exchange_request (request_id, listing_id, requester_pharmacy_id, requester_pharmacy_name, seller_pharmacy_id, medicine_name, requested_quantity, offered_price, request_message, status)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE status = VALUES(status)
        """;
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setString(1, r.getRequestId());
            ps.setString(2, r.getListingId());
            ps.setString(3, r.getRequesterPharmacyId());
            ps.setString(4, r.getRequesterPharmacyName());
            ps.setString(5, r.getSellerPharmacyId());
            ps.setString(6, r.getMedicineName());
            ps.setInt(7, r.getRequestedQuantity());
            ps.setDouble(8, r.getOfferedPrice());
            ps.setString(9, r.getRequestMessage());
            ps.setString(10, r.getStatus().name());
            ps.executeUpdate();
        }
    }

    @Override
    public synchronized ExchangeRequest findRequestById(String requestId) {
        return requests.get(requestId);
    }

    @Override
    public synchronized List<ExchangeRequest> findAllRequests() {
        return new ArrayList<>(requests.values());
    }

    @Override
    public synchronized List<ExchangeRequest> findRequestsByRequester(String requesterPharmacyId) {
        List<ExchangeRequest> result = new ArrayList<>();
        for (ExchangeRequest r : requests.values()) {
            if (r.getRequesterPharmacyId().equalsIgnoreCase(requesterPharmacyId)) {
                result.add(r);
            }
        }
        return result;
    }

    @Override
    public synchronized List<ExchangeRequest> findRequestsForSeller(String sellerPharmacyId) {
        List<ExchangeRequest> result = new ArrayList<>();
        for (ExchangeRequest r : requests.values()) {
            if (r.getSellerPharmacyId().equalsIgnoreCase(sellerPharmacyId)) {
                result.add(r);
            }
        }
        return result;
    }

    @Override
    public synchronized List<ExchangeRequest> findRequestsByListingId(String listingId) {
        List<ExchangeRequest> result = new ArrayList<>();
        for (ExchangeRequest r : requests.values()) {
            if (r.getListingId().equalsIgnoreCase(listingId)) {
                result.add(r);
            }
        }
        return result;
    }

    @Override
    public synchronized void updateListingAndRequest(ExchangeListing listing, ExchangeRequest request) {
        if (listing != null && listing.getListingId() != null) {
            listings.put(listing.getListingId(), listing);
        }
        if (request != null && request.getRequestId() != null) {
            requests.put(request.getRequestId(), request);
        }
        if (dbPersistenceEnabled && listing != null && request != null) {
            new Thread(() -> persistListingAndRequestTransaction(listing, request), "DbTxSync-Worker").start();
        }
    }

    /**
     * Atomically updates both exchange_listing and exchange_request in a single JDBC transaction
     * using setAutoCommit(false), commit(), and rollback() on SQLException.
     */
    private void persistListingAndRequestTransaction(ExchangeListing l, ExchangeRequest r) {
        try (Connection con = DBConnection.connectToMySql()) {
            if (con == null) {
                return;
            }
            boolean originalAutoCommit = con.getAutoCommit();
            try {
                con.setAutoCommit(false);
                upsertListingStatement(con, l);
                upsertRequestStatement(con, r);
                con.commit();
            } catch (SQLException txEx) {
                System.err.printf("[ExchangeRepository] Transaction rollback (SQLState=%s, ErrorCode=%d): %s%n",
                        txEx.getSQLState(), txEx.getErrorCode(), txEx.getMessage());
                try {
                    con.rollback();
                } catch (SQLException rbEx) {
                    System.err.println("[ExchangeRepository] Rollback notice: " + rbEx.getMessage());
                }
            } finally {
                try {
                    con.setAutoCommit(originalAutoCommit);
                } catch (SQLException ignored) {
                }
            }
        } catch (Exception e) {
            System.err.println("[ExchangeRepository] DB transaction notice: " + e.getMessage());
        }
    }

    // --- Transfer Operations ---
    @Override
    public synchronized void saveTransfer(StockTransfer transfer) {
        if (transfer != null && transfer.getTransferId() != null) {
            transfers.put(transfer.getTransferId(), transfer);
            if (dbPersistenceEnabled) {
                new Thread(() -> persistTransferToDb(transfer), "DbTransferSave-Worker").start();
            }
        }
    }

    @Override
    public synchronized void updateTransfer(StockTransfer transfer) {
        if (transfer != null && transfer.getTransferId() != null) {
            transfers.put(transfer.getTransferId(), transfer);
            if (dbPersistenceEnabled) {
                new Thread(() -> persistTransferToDb(transfer), "DbTransferUpdate-Worker").start();
            }
        }
    }

    private void persistTransferToDb(StockTransfer t) {
        try (Connection con = DBConnection.connectToMySql()) {
            if (con != null) {
                String sql = """
                    INSERT INTO stock_transfer (transfer_id, request_id, listing_id, source_pharmacy_id, source_pharmacy_name, destination_pharmacy_id, destination_pharmacy_name, medicine_name, batch_number, quantity, total_price, status, tracking_number)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON DUPLICATE KEY UPDATE status = VALUES(status)
                """;
                try (PreparedStatement ps = con.prepareStatement(sql)) {
                    ps.setString(1, t.getTransferId());
                    ps.setString(2, t.getRequestId());
                    ps.setString(3, t.getListingId());
                    ps.setString(4, t.getSourcePharmacyId());
                    ps.setString(5, t.getSourcePharmacyName());
                    ps.setString(6, t.getDestinationPharmacyId());
                    ps.setString(7, t.getDestinationPharmacyName());
                    ps.setString(8, t.getMedicineName());
                    ps.setString(9, t.getBatchNumber());
                    ps.setInt(10, t.getQuantity());
                    ps.setDouble(11, t.getTotalPrice());
                    ps.setString(12, t.getStatus().name());
                    ps.setString(13, t.getTrackingNumber());
                    ps.executeUpdate();
                }
            }
        } catch (Exception e) {
            System.err.println("[ExchangeRepository] DB saveTransfer notice: " + e.getMessage());
        }
    }

    @Override
    public synchronized StockTransfer findTransferById(String transferId) {
        return transfers.get(transferId);
    }

    @Override
    public synchronized List<StockTransfer> findAllTransfers() {
        return new ArrayList<>(transfers.values());
    }

    @Override
    public synchronized List<StockTransfer> findTransfersByPharmacy(String pharmacyId) {
        List<StockTransfer> result = new ArrayList<>();
        for (StockTransfer t : transfers.values()) {
            if (t.getSourcePharmacyId().equalsIgnoreCase(pharmacyId)
                    || t.getDestinationPharmacyId().equalsIgnoreCase(pharmacyId)) {
                result.add(t);
            }
        }
        return result;
    }
}
