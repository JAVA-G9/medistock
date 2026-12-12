package org.example.medistock.model;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/**
 * ExpiryRecord model owned by Member 4 (Expiry, Notifications & Reports).
 * <p>
 * Data Model &amp; Guided Project Role:
 * Represents a tracked medicine batch's expiration lifecycle, dynamically computed days
 * remaining, financial at-risk valuation, and risk classification ({@link ExpiryStatus}).
 * Implements {@link Comparable} to support natural urgency ordering (most urgent first)
 * across Stream pipelines and JavaFX TableView collections.
 * </p>
 */
public class ExpiryRecord implements Comparable<ExpiryRecord> {

    private static final DateTimeFormatter DISPLAY_DATE_FORMATTER = DateTimeFormatter.ofPattern("dd MMM yyyy");

    public enum ExpiryStatus {
        EXPIRED,        // Days < 0
        CRITICAL,       // Days <= 15
        EXPIRING_SOON,  // Days <= 30
        ATTENTION,      // Days <= 60
        SAFE;           // Days > 60

        /**
         * Classifies a batch's expiration risk level from remaining days.
         *
         * @param daysRemaining days between today and expiry date (negative if past due)
         * @return classified {@link ExpiryStatus}
         */
        public static ExpiryStatus fromDaysRemaining(long daysRemaining) {
            if (daysRemaining < 0) {
                return EXPIRED;
            } else if (daysRemaining <= 15) {
                return CRITICAL;
            } else if (daysRemaining <= 30) {
                return EXPIRING_SOON;
            } else if (daysRemaining <= 60) {
                return ATTENTION;
            }
            return SAFE;
        }
    }

    private String recordId;
    private int batchId;
    private String medicineName;
    private String batchNumber;
    private LocalDate expiryDate;
    private long daysRemaining;
    private int quantity;
    private double unitPrice;
    private String pharmacyId;
    private ExpiryStatus status;
    private LocalDateTime recordedAt;

    public ExpiryRecord() {
        this.recordedAt = LocalDateTime.now();
    }

    public ExpiryRecord(String recordId, int batchId, String medicineName, String batchNumber,
                        LocalDate expiryDate, long daysRemaining, int quantity,
                        double unitPrice, String pharmacyId, ExpiryStatus status) {
        this.recordId = recordId;
        this.batchId = batchId;
        this.medicineName = medicineName;
        this.batchNumber = batchNumber;
        this.expiryDate = expiryDate;
        this.daysRemaining = daysRemaining;
        this.quantity = quantity;
        this.unitPrice = unitPrice;
        this.pharmacyId = pharmacyId;
        this.status = status;
        this.recordedAt = LocalDateTime.now();
    }

    public String getRecordId() {
        return recordId;
    }

    public void setRecordId(String recordId) {
        this.recordId = recordId;
    }

    public int getBatchId() {
        return batchId;
    }

    public void setBatchId(int batchId) {
        this.batchId = batchId;
    }

    public String getMedicineName() {
        return medicineName;
    }

    public void setMedicineName(String medicineName) {
        this.medicineName = medicineName;
    }

    public String getBatchNumber() {
        return batchNumber;
    }

    public void setBatchNumber(String batchNumber) {
        this.batchNumber = batchNumber;
    }

    public LocalDate getExpiryDate() {
        return expiryDate;
    }

    public void setExpiryDate(LocalDate expiryDate) {
        this.expiryDate = expiryDate;
    }

    public String getFormattedExpiryDate() {
        return expiryDate != null ? expiryDate.format(DISPLAY_DATE_FORMATTER) : "N/A";
    }

    public long getDaysRemaining() {
        return daysRemaining;
    }

    public void setDaysRemaining(long daysRemaining) {
        this.daysRemaining = daysRemaining;
    }

    public String getDaysRemainingDisplay() {
        if (daysRemaining < 0) {
            return Math.abs(daysRemaining) + " days ago";
        } else if (daysRemaining == 0) {
            return "Expires Today";
        } else {
            return daysRemaining + " days left";
        }
    }

    public int getQuantity() {
        return quantity;
    }

    public void setQuantity(int quantity) {
        if (quantity < 0) {
            throw new IllegalArgumentException("Quantity cannot be negative: " + quantity);
        }
        this.quantity = quantity;
    }

    public double getUnitPrice() {
        return unitPrice;
    }

    public void setUnitPrice(double unitPrice) {
        if (unitPrice < 0) {
            throw new IllegalArgumentException("Unit price cannot be negative: " + unitPrice);
        }
        this.unitPrice = unitPrice;
    }

    public double getTotalValue() {
        return quantity * unitPrice;
    }

    public String getFormattedTotalValue() {
        return String.format("$%.2f", getTotalValue());
    }

    public String getPharmacyId() {
        return pharmacyId;
    }

    public void setPharmacyId(String pharmacyId) {
        this.pharmacyId = pharmacyId;
    }

    public ExpiryStatus getStatus() {
        return status;
    }

    public void setStatus(ExpiryStatus status) {
        this.status = status;
    }

    public String getStatusDisplayName() {
        return status != null ? status.name().replace('_', ' ') : "UNKNOWN";
    }

    public String getStatusBadgeStyle() {
        if (status == null) return "-fx-background-color: #e2e8f0; -fx-text-fill: #475569;";
        return switch (status) {
            case EXPIRED -> "-fx-background-color: #fee2e2; -fx-text-fill: #991b1b; -fx-font-weight: bold; -fx-padding: 3 8; -fx-background-radius: 12;";
            case CRITICAL -> "-fx-background-color: #ffedd5; -fx-text-fill: #9a3412; -fx-font-weight: bold; -fx-padding: 3 8; -fx-background-radius: 12;";
            case EXPIRING_SOON -> "-fx-background-color: #fef3c7; -fx-text-fill: #92400e; -fx-font-weight: bold; -fx-padding: 3 8; -fx-background-radius: 12;";
            case ATTENTION -> "-fx-background-color: #e0e7ff; -fx-text-fill: #3730a3; -fx-font-weight: bold; -fx-padding: 3 8; -fx-background-radius: 12;";
            case SAFE -> "-fx-background-color: #d1fae5; -fx-text-fill: #065f46; -fx-font-weight: bold; -fx-padding: 3 8; -fx-background-radius: 12;";
        };
    }

    public boolean isUrgent() {
        return status == ExpiryStatus.EXPIRED || status == ExpiryStatus.CRITICAL || status == ExpiryStatus.EXPIRING_SOON;
    }

    public LocalDateTime getRecordedAt() {
        return recordedAt;
    }

    public void setRecordedAt(LocalDateTime recordedAt) {
        this.recordedAt = recordedAt;
    }

    /**
     * Validates core invariant fields on this expiry record.
     *
     * @throws IllegalArgumentException if required fields are missing or numeric values are invalid
     */
    public void validate() {
        if (batchNumber == null || batchNumber.isBlank()) {
            throw new IllegalArgumentException("Batch number is required.");
        }
        if (medicineName == null || medicineName.isBlank()) {
            throw new IllegalArgumentException("Medicine name is required.");
        }
        if (expiryDate == null) {
            throw new IllegalArgumentException("Expiry date is required.");
        }
        if (quantity < 0) {
            throw new IllegalArgumentException("Quantity cannot be negative.");
        }
        if (unitPrice < 0) {
            throw new IllegalArgumentException("Unit price cannot be negative.");
        }
    }

    @Override
    public int compareTo(ExpiryRecord other) {
        if (other == null) {
            return -1;
        }
        int cmp = Long.compare(this.daysRemaining, other.daysRemaining);
        if (cmp != 0) {
            return cmp;
        }
        String leftBatch = this.batchNumber != null ? this.batchNumber : "";
        String rightBatch = other.batchNumber != null ? other.batchNumber : "";
        return leftBatch.compareToIgnoreCase(rightBatch);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof ExpiryRecord other)) return false;
        return Objects.equals(batchNumber, other.batchNumber)
                && Objects.equals(pharmacyId, other.pharmacyId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(batchNumber, pharmacyId);
    }

    @Override
    public String toString() {
        return String.format("[%s] %s (Batch: %s) - %s (%d days)", status, medicineName, batchNumber, expiryDate, daysRemaining);
    }
}
