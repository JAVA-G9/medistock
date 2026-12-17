package org.example.medistock.repository.notification;

import org.example.medistock.model.Notification;
import org.example.medistock.util.DBConnection;

import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Repository layer for Notification persistence against MySQL (TiDB Cloud).
 * Supports thread-safe operations, prepared statements, and fallback in-memory caching.
 * Owned by Member 4 (Expiry, Notifications & Reports).
 */
public class NotificationRepository {

    private static NotificationRepository instance;
    private final Map<String, CopyOnWriteArrayList<Notification>> cacheByPharmacy = new ConcurrentHashMap<>();
    private final Map<String, Notification> cacheMap = new ConcurrentHashMap<>();
    private final Map<String, Long> lastFetchByPharmacy = new ConcurrentHashMap<>();
    private final Set<String> pendingPersistIds = ConcurrentHashMap.newKeySet();
    private final Set<String> deletedIds = ConcurrentHashMap.newKeySet();
    private static final long CACHE_TTL_MS = 300_000; // 5-minute memory cache for 0ms instant tab switching
    private volatile boolean tablesChecked = false;
    private final boolean dbEnabled;

    public NotificationRepository() {
        this(true);
    }

    public NotificationRepository(boolean dbEnabled) {
        this.dbEnabled = dbEnabled;
        if (dbEnabled) {
            initDatabase();
        }
        // No seed data - all notifications are fetched live from TiDB Cloud
    }

    public static synchronized NotificationRepository getInstance() {
        if (instance == null) {
            instance = new NotificationRepository();
        }
        return instance;
    }

    /**
     * Initializes database tables if not already present.
     */
    private synchronized void initDatabase() {
        if (tablesChecked || !dbEnabled) return;
        try (Connection con = DBConnection.connectToMySql()) {
            if (con != null) {
                try (Statement stmt = con.createStatement()) {
                    String sql = """
                        CREATE TABLE IF NOT EXISTS notification (
                            notification_id VARCHAR(100) PRIMARY KEY,
                            pharmacy_id VARCHAR(50) NOT NULL,
                            title VARCHAR(255) NOT NULL,
                            message TEXT NOT NULL,
                            type VARCHAR(50) NOT NULL,
                            priority VARCHAR(50) NOT NULL DEFAULT 'NORMAL',
                            is_read BOOLEAN NOT NULL DEFAULT FALSE,
                            created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                            INDEX idx_pharmacy_read (pharmacy_id, is_read)
                        )
                    """;
                    stmt.executeUpdate(sql);
                    System.out.println("[NotificationRepository] Table 'notification' verified/initialized.");
                    tablesChecked = true;
                }
            }
        } catch (Exception e) {
            System.err.println("[NotificationRepository] Failed to initialize table: " + e.getMessage());
        }
    }

    private String normalizePharmacyId(String pharmacyId) {
        if (pharmacyId == null) return null;
        String trimmed = pharmacyId.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private CopyOnWriteArrayList<Notification> getOrCreatePharmacyCache(String pharmacyId) {
        return cacheByPharmacy.computeIfAbsent(pharmacyId, k -> new CopyOnWriteArrayList<>());
    }

    private String validateTargetPharmacyId(Notification n) {
        if (n == null || n.getNotificationId() == null) return null;
        String pharmacyId = normalizePharmacyId(n.getPharmacyId());
        return (pharmacyId == null || "ALL".equalsIgnoreCase(pharmacyId)) ? null : pharmacyId;
    }

    private void markRemoved(Notification n) {
        String id = n.getNotificationId();
        deletedIds.add(id);
        pendingPersistIds.remove(id);
        cacheMap.remove(id);
    }

    private void executeAsyncUpdate(String threadName, String sql, String param, String errorContext) {
        if (!dbEnabled) return;
        new Thread(() -> {
            try (Connection con = DBConnection.connectToMySql()) {
                if (con != null) {
                    try (PreparedStatement ps = con.prepareStatement(sql)) {
                        ps.setString(1, param);
                        ps.executeUpdate();
                    }
                }
            } catch (Exception e) {
                System.err.println("[NotificationRepository] " + errorContext + ": " + e.getMessage());
            }
        }, threadName).start();
    }

    /**
     * Immediately places a newly created notification into the target pharmacy's in-memory cache
     * and marks it as pending DB persistence so async UI reads reflect it immediately.
     */
    public void cachePendingNotification(Notification n) {
        String pharmacyId = validateTargetPharmacyId(n);
        if (pharmacyId == null) return;

        deletedIds.remove(n.getNotificationId());
        pendingPersistIds.add(n.getNotificationId());
        upsertInMemoryCache(pharmacyId, n);
    }

    private void upsertInMemoryCache(String pharmacyId, Notification n) {
        cacheMap.put(n.getNotificationId(), n);
        CopyOnWriteArrayList<Notification> pharmacyList = getOrCreatePharmacyCache(pharmacyId);
        pharmacyList.removeIf(item -> item.getNotificationId().equals(n.getNotificationId()));
        pharmacyList.add(0, n); // newest first
    }

    public void save(Notification n) {
        String pharmacyId = validateTargetPharmacyId(n);
        if (pharmacyId == null || deletedIds.contains(n.getNotificationId())) return;

        upsertInMemoryCache(pharmacyId, n);
        persistToDatabase(n);
    }

    /**
     * Persists a notification to the database without re-adding it if it was already deleted.
     */
    public void persistToDatabase(Notification n) {
        String pharmacyId = validateTargetPharmacyId(n);
        if (pharmacyId == null) return;

        if (!dbEnabled || deletedIds.contains(n.getNotificationId())) {
            pendingPersistIds.remove(n.getNotificationId());
            return;
        }

        try (Connection con = DBConnection.connectToMySql()) {
            if (con != null) {
                String sql = """
                    INSERT INTO notification (notification_id, pharmacy_id, title, message, type, priority, is_read, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    ON DUPLICATE KEY UPDATE is_read = VALUES(is_read), priority = VALUES(priority)
                """;
                try (PreparedStatement ps = con.prepareStatement(sql)) {
                    ps.setString(1, n.getNotificationId());
                    ps.setString(2, pharmacyId);
                    ps.setString(3, n.getTitle());
                    ps.setString(4, n.getMessage());
                    ps.setString(5, n.getType().name());
                    ps.setString(6, n.getPriority().name());
                    ps.setBoolean(7, n.isRead());
                    ps.setTimestamp(8, Timestamp.valueOf(n.getCreatedAt() != null ? n.getCreatedAt() : LocalDateTime.now()));
                    ps.executeUpdate();
                }
            }
        } catch (Exception e) {
            System.err.println("[NotificationRepository] Error saving notification to DB: " + e.getMessage());
        } finally {
            pendingPersistIds.remove(n.getNotificationId());
        }
    }

    public List<Notification> findByPharmacyId(String pharmacyId) {
        return findByPharmacyId(pharmacyId, false);
    }

    /**
     * Instantaneous memory-only read without touching network or DB.
     */
    public List<Notification> getCachedNotifications(String pharmacyId) {
        String normalized = normalizePharmacyId(pharmacyId);
        if (normalized == null) {
            return new ArrayList<>();
        }
        CopyOnWriteArrayList<Notification> list = cacheByPharmacy.get(normalized);
        return list != null ? new ArrayList<>(list) : new ArrayList<>();
    }

    public int getCachedUnreadCount(String pharmacyId) {
        String normalized = normalizePharmacyId(pharmacyId);
        if (normalized == null) {
            return 0;
        }
        int count = 0;
        CopyOnWriteArrayList<Notification> list = cacheByPharmacy.get(normalized);
        if (list != null) {
            for (Notification n : list) {
                if (!n.isRead()) {
                    count++;
                }
            }
        }
        return count;
    }

    public List<Notification> findByPharmacyId(String pharmacyId, boolean forceRefresh) {
        String normalized = normalizePharmacyId(pharmacyId);
        if (normalized == null) {
            return new ArrayList<>();
        }

        long now = System.currentTimeMillis();
        Long lastFetch = lastFetchByPharmacy.get(normalized);
        if (!forceRefresh && lastFetch != null && (now - lastFetch < CACHE_TTL_MS)) {
            return getCachedNotifications(normalized);
        }

        if (!dbEnabled) {
            lastFetchByPharmacy.put(normalized, now);
            return getCachedNotifications(normalized);
        }

        List<Notification> dbList = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        try (Connection con = DBConnection.connectToMySql()) {
            if (con != null) {
                String sql = "SELECT * FROM notification WHERE pharmacy_id = ? ORDER BY created_at DESC";
                try (PreparedStatement ps = con.prepareStatement(sql)) {
                    ps.setString(1, normalized);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            Notification n = mapResultSet(rs);
                            if (!deletedIds.contains(n.getNotificationId())) {
                                dbList.add(n);
                                seenIds.add(n.getNotificationId());
                                cacheMap.put(n.getNotificationId(), n);
                            }
                        }
                    }
                }

                // Preserve any locally created notifications still queued for background DB persistence
                List<Notification> merged = new ArrayList<>();
                for (Notification cached : getCachedNotifications(normalized)) {
                    if (pendingPersistIds.contains(cached.getNotificationId())
                            && !deletedIds.contains(cached.getNotificationId())
                            && !seenIds.contains(cached.getNotificationId())) {
                        merged.add(cached);
                        seenIds.add(cached.getNotificationId());
                    }
                }
                merged.addAll(dbList);

                CopyOnWriteArrayList<Notification> pharmacyCache = getOrCreatePharmacyCache(normalized);
                pharmacyCache.clear();
                pharmacyCache.addAll(merged);
                lastFetchByPharmacy.put(normalized, System.currentTimeMillis());
                return new ArrayList<>(pharmacyCache);
            }
        } catch (Exception e) {
            System.err.println("[NotificationRepository] DB query failed, falling back to cache: " + e.getMessage());
        }

        // Fallback to this pharmacy's cache only
        return getCachedNotifications(normalized);
    }

    public List<Notification> findUnreadByPharmacyId(String pharmacyId) {
        List<Notification> all = findByPharmacyId(pharmacyId, false);
        List<Notification> unread = new ArrayList<>();
        for (Notification n : all) {
            if (!n.isRead()) {
                unread.add(n);
            }
        }
        return unread;
    }

    public void markAsRead(String notificationId) {
        if (notificationId == null || notificationId.isBlank()) return;
        Notification n = cacheMap.get(notificationId);
        if (n != null) {
            n.setRead(true);
            String pId = normalizePharmacyId(n.getPharmacyId());
            if (pId != null) {
                for (Notification item : getOrCreatePharmacyCache(pId)) {
                    if (item.getNotificationId().equals(notificationId)) {
                        item.setRead(true);
                    }
                }
            }
        }
        executeAsyncUpdate("NotifMarkRead-Worker",
                "UPDATE notification SET is_read = TRUE WHERE notification_id = ?",
                notificationId, "Failed to mark as read in DB");
    }

    public void markAllAsRead(String pharmacyId) {
        String normalized = normalizePharmacyId(pharmacyId);
        if (normalized == null) return;

        for (Notification n : getOrCreatePharmacyCache(normalized)) {
            n.setRead(true);
        }
        executeAsyncUpdate("NotifMarkAllRead-Worker",
                "UPDATE notification SET is_read = TRUE WHERE pharmacy_id = ?",
                normalized, "Failed to mark all as read");
    }

    public void delete(String notificationId) {
        if (notificationId == null || notificationId.isBlank()) return;
        deletedIds.add(notificationId);
        pendingPersistIds.remove(notificationId);
        Notification removed = cacheMap.remove(notificationId);
        if (removed != null) {
            String pId = normalizePharmacyId(removed.getPharmacyId());
            if (pId != null) {
                getOrCreatePharmacyCache(pId).removeIf(n -> n.getNotificationId().equals(notificationId));
            }
        } else {
            for (CopyOnWriteArrayList<Notification> list : cacheByPharmacy.values()) {
                list.removeIf(n -> n.getNotificationId().equals(notificationId));
            }
        }
        executeAsyncUpdate("NotifDelete-Worker",
                "DELETE FROM notification WHERE notification_id = ?",
                notificationId, "Failed to delete notification");
    }

    public void clearRead(String pharmacyId) {
        String normalized = normalizePharmacyId(pharmacyId);
        if (normalized == null) return;

        CopyOnWriteArrayList<Notification> list = getOrCreatePharmacyCache(normalized);
        List<Notification> toRemove = new ArrayList<>();
        for (Notification n : list) {
            if (n.isRead()) {
                toRemove.add(n);
                markRemoved(n);
            }
        }
        list.removeAll(toRemove);
        executeAsyncUpdate("NotifClearRead-Worker",
                "DELETE FROM notification WHERE pharmacy_id = ? AND is_read = TRUE",
                normalized, "Failed to clear read notifications");
    }

    public void clearAll(String pharmacyId) {
        String normalized = normalizePharmacyId(pharmacyId);
        if (normalized == null) return;

        CopyOnWriteArrayList<Notification> list = getOrCreatePharmacyCache(normalized);
        for (Notification n : list) {
            markRemoved(n);
        }
        list.clear();
        executeAsyncUpdate("NotifClearAll-Worker",
                "DELETE FROM notification WHERE pharmacy_id = ?",
                normalized, "Failed to clear notifications");
    }

    private Notification mapResultSet(ResultSet rs) throws SQLException {
        Notification n = new Notification();
        n.setNotificationId(rs.getString("notification_id"));
        n.setPharmacyId(rs.getString("pharmacy_id"));
        n.setTitle(rs.getString("title"));
        n.setMessage(rs.getString("message"));
        n.setType(Notification.NotificationType.valueOf(rs.getString("type")));
        n.setPriority(Notification.Priority.valueOf(rs.getString("priority")));
        n.setRead(rs.getBoolean("is_read"));
        Timestamp ts = rs.getTimestamp("created_at");
        n.setCreatedAt(ts != null ? ts.toLocalDateTime() : LocalDateTime.now());
        return n;
    }
}
