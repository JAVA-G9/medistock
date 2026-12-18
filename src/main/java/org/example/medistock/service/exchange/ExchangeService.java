package org.example.medistock.service.exchange;

import org.example.medistock.concurrency.EventProducer;
import org.example.medistock.model.ExchangeListing;
import org.example.medistock.model.ExchangeRequest;
import org.example.medistock.model.StockTransfer;
import org.example.medistock.repository.exchange.ExchangeRepository;
import org.example.medistock.repository.exchange.InMemoryExchangeRepository;
import org.example.medistock.util.CsvCodec;

import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Core business service for Stock Exchange and Requests.
 * Folder: service/exchange/
 * Owned by Member 3 (Stock Exchange & Requests).
 * Coordinates listings, requests, atomic stock reservation, transfers,
 * and event publishing to the shared queue.
 */
public class ExchangeService {

    private static ExchangeService instance;

    private final ExchangeRepository exchangeRepository;
    private final EventProducer eventProducer;
    private final AtomicInteger listingIdGenerator = new AtomicInteger(1000);
    private final AtomicInteger requestIdGenerator = new AtomicInteger(5000);
    private final AtomicInteger transferIdGenerator = new AtomicInteger(8000);
    private volatile boolean suppressEvents = false;

    public ExchangeService() {
        this(new InMemoryExchangeRepository(), new EventProducer());
    }

    public ExchangeService(ExchangeRepository exchangeRepository, EventProducer eventProducer) {
        this.exchangeRepository = exchangeRepository;
        this.eventProducer = eventProducer;
        if (exchangeRepository.findAllListings().isEmpty()) {
            initSampleData();
        } else {
            syncIdGeneratorsFromRepository();
        }
    }

    private void syncIdGeneratorsFromRepository() {
        listingIdGenerator.set(extractMaxIdSuffix(
                exchangeRepository.findAllListings().stream().map(ExchangeListing::getListingId).toList(),
                "LST-", 1000));
        requestIdGenerator.set(extractMaxIdSuffix(
                exchangeRepository.findAllRequests().stream().map(ExchangeRequest::getRequestId).toList(),
                "REQ-", 5000));
        transferIdGenerator.set(extractMaxIdSuffix(
                exchangeRepository.findAllTransfers().stream().map(StockTransfer::getTransferId).toList(),
                "TRF-", 8000));
    }

    private static int extractMaxIdSuffix(List<String> ids, String prefix, int defaultFloor) {
        int max = defaultFloor;
        for (String id : ids) {
            if (id != null && id.startsWith(prefix)) {
                try {
                    int num = Integer.parseInt(id.substring(prefix.length()).trim());
                    if (num > max) {
                        max = num;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return max;
    }

    public static synchronized ExchangeService getInstance() {
        if (instance == null) {
            instance = new ExchangeService();
        }
        return instance;
    }

    private org.example.medistock.concurrency.ExchangeWorker exchangeWorker;

    public synchronized void ensureWorkerStarted() {
        if (exchangeWorker == null) {
            exchangeWorker = new org.example.medistock.concurrency.ExchangeWorker(this, 5000);
            exchangeWorker.start();
        }
    }

    private void initSampleData() {
        suppressEvents = true;
        try {
            final String PHARM1_ID = "PHARM-001";
            final String PHARM1_NAME = "Apex Care Pharmacy (Metro City)";
            final String PHARM2_ID = "PHARM-002";
            final String PHARM2_NAME = "City Health Drugstore (Riverdale)";
            final String PHARM3_ID = "PHARM-003";
            final String PHARM3_NAME = "GreenCross LifeSciences (Green Valley)";

            // --- Antibiotics & Anti-Infectives (6) ---
            ExchangeListing l1 = createListing(PHARM1_ID, PHARM1_NAME, "Amoxicillin 500mg",
                    "AMX-2026-09", LocalDate.now().plusMonths(3), 120, 85.0, "Surplus stock, 35% discount for bulk exchange");

            ExchangeListing l2 = createListing(PHARM2_ID, PHARM2_NAME, "Azithromycin 500mg",
                    "AZI-2026-10", LocalDate.now().plusMonths(2), 70, 115.0, "Near-expiry batch, blister-packed");

            ExchangeListing l3 = createListing(PHARM1_ID, PHARM1_NAME, "Ciprofloxacin 500mg",
                    "CIP-2026-11", LocalDate.now().plusMonths(4), 90, 62.0, "Surplus warehouse stock");

            ExchangeListing l4 = createListing(PHARM1_ID, PHARM1_NAME, "Augmentin 625 Duo",
                    "AUG-2026-08", LocalDate.now().plusMonths(2), 50, 165.0, "High demand antibiotic, exp in 60 days");

            ExchangeListing l19 = createListing(PHARM3_ID, PHARM3_NAME, "Doxycycline 100mg",
                    "DOX-2026-10", LocalDate.now().plusMonths(5), 110, 54.0, "Sealed strips, dry storage verified");

            ExchangeListing l20 = createListing(PHARM3_ID, PHARM3_NAME, "Cefixime 200mg",
                    "CEF-2026-09", LocalDate.now().plusMonths(3), 85, 112.0, "Surplus broad-spectrum cephalosporin");

            // --- Analgesics & Antipyretics (5) ---
            ExchangeListing l5 = createListing(PHARM2_ID, PHARM2_NAME, "Paracetamol 650mg (Dolo)",
                    "PCM-2026-12", LocalDate.now().plusMonths(5), 350, 28.0, "Overstocked monsoon batch, fast-moving");

            ExchangeListing l6 = createListing(PHARM2_ID, PHARM2_NAME, "Ibuprofen 400mg",
                    "IBU-2026-09", LocalDate.now().plusMonths(3), 140, 34.0, "Surplus inventory from seasonal order");

            ExchangeListing l7 = createListing(PHARM1_ID, PHARM1_NAME, "Tramadol 50mg",
                    "TRM-2026-11", LocalDate.now().plusMonths(4), 60, 92.0, "Schedule H1 drug, verified chain-of-custody");

            ExchangeListing l21 = createListing(PHARM3_ID, PHARM3_NAME, "Aceclofenac + Paracetamol",
                    "ACP-2026-08", LocalDate.now().plusMonths(4), 160, 58.0, "Orthopedic clinic surplus strips");

            ExchangeListing l22 = createListing(PHARM1_ID, PHARM1_NAME, "Diclofenac Gel 30g",
                    "DFG-2026-12", LocalDate.now().plusMonths(6), 95, 76.0, "Topical analgesic tubes, sealed cartons");

            // --- Chronic Care: Cardiac & Diabetes (8) ---
            ExchangeListing l8 = createListing(PHARM1_ID, PHARM1_NAME, "Metformin 500mg SR",
                    "MET-2026-10", LocalDate.now().plusMonths(4), 180, 42.0, "Surplus diabetes maintenance stock");

            ExchangeListing l9 = createListing(PHARM2_ID, PHARM2_NAME, "Glimepiride 2mg",
                    "GLM-2026-12", LocalDate.now().plusMonths(6), 110, 55.0, "Standard strip packs, verified storage");

            ExchangeListing l10 = createListing(PHARM1_ID, PHARM1_NAME, "Telmisartan 40mg",
                    "TEL-2026-09", LocalDate.now().plusMonths(3), 130, 78.0, "Hypertension maintenance surplus");

            ExchangeListing l11 = createListing(PHARM1_ID, PHARM1_NAME, "Atorvastatin 10mg",
                    "ATV-2026-11", LocalDate.now().plusMonths(5), 85, 95.0, "Lipid-lowering surplus stock");

            ExchangeListing l12 = createListing(PHARM2_ID, PHARM2_NAME, "Amlodipine 5mg",
                    "AML-2026-08", LocalDate.now().plusMonths(2), 160, 32.0, "Near expiry 60-day batch, 40% discount");

            ExchangeListing l23 = createListing(PHARM3_ID, PHARM3_NAME, "Rosuvastatin 10mg",
                    "RSV-2026-11", LocalDate.now().plusMonths(5), 100, 128.0, "Cardiac care surplus, original manufacturer seal");

            ExchangeListing l24 = createListing(PHARM2_ID, PHARM2_NAME, "Clopidogrel 75mg",
                    "CLP-2026-10", LocalDate.now().plusMonths(4), 90, 88.0, "Antiplatelet surplus stock");

            ExchangeListing l25 = createListing(PHARM3_ID, PHARM3_NAME, "Losartan 50mg",
                    "LOS-2026-09", LocalDate.now().plusMonths(3), 145, 64.0, "Antihypertensive strips from bulk order");

            // --- Gastrointestinal & Antacids (5) ---
            ExchangeListing l13 = createListing(PHARM2_ID, PHARM2_NAME, "Pantoprazole 40mg (Pan-40)",
                    "PAN-2026-10", LocalDate.now().plusMonths(4), 220, 72.0, "High demand PPI, original carton");

            ExchangeListing l14 = createListing(PHARM1_ID, PHARM1_NAME, "Omeprazole 20mg",
                    "OME-2026-09", LocalDate.now().plusMonths(3), 95, 46.0, "Surplus capsules batch");

            ExchangeListing l15 = createListing(PHARM2_ID, PHARM2_NAME, "Ondansetron 4mg",
                    "OND-2026-11", LocalDate.now().plusMonths(5), 75, 48.0, "Antiemetic stock, dry storage maintained");

            ExchangeListing l26 = createListing(PHARM3_ID, PHARM3_NAME, "Rabeprazole + Domperidone",
                    "RBD-2026-12", LocalDate.now().plusMonths(6), 130, 84.0, "Sustained-release capsules surplus");

            ExchangeListing l27 = createListing(PHARM1_ID, PHARM1_NAME, "ORS Rehydration Sachet",
                    "ORS-2026-10", LocalDate.now().plusMonths(7), 300, 19.0, "WHO-formula electrolyte sachets");

            // --- Respiratory & Antiallergic (5) ---
            ExchangeListing l16 = createListing(PHARM3_ID, PHARM3_NAME, "Montelukast + Levocetirizine",
                    "MLC-2026-09", LocalDate.now().plusMonths(3), 150, 108.0, "Montair-LC equivalent, seasonal surplus");

            ExchangeListing l17 = createListing(PHARM1_ID, PHARM1_NAME, "Cetirizine 10mg",
                    "CET-2026-12", LocalDate.now().plusMonths(6), 260, 18.0, "Bulk antihistamine strips");

            ExchangeListing l18 = createListing(PHARM2_ID, PHARM2_NAME, "Budesonide Inhaler 200mcg",
                    "BUD-2026-07", LocalDate.now().plusMonths(2), 30, 275.0, "Sealed inhalers, temp-controlled storage");

            ExchangeListing l28 = createListing(PHARM3_ID, PHARM3_NAME, "Levosalbutamol Syrup 100ml",
                    "LVS-2026-11", LocalDate.now().plusMonths(4), 65, 96.0, "Pediatric bronchodilator bottles");

            ExchangeListing l29 = createListing(PHARM2_ID, PHARM2_NAME, "Fexofenadine 120mg",
                    "FEX-2026-12", LocalDate.now().plusMonths(5), 115, 102.0, "Non-drowsy antihistamine surplus");

            // --- Vitamins, Supplements & Dermatology (5) ---
            ExchangeListing l30 = createListing(PHARM1_ID, PHARM1_NAME, "Vitamin D3 60000 IU",
                    "VD3-2026-10", LocalDate.now().plusMonths(7), 120, 135.0, "Weekly softgel capsules, clinic surplus");

            ExchangeListing l31 = createListing(PHARM2_ID, PHARM2_NAME, "Calcium + Vitamin D3 (Shelcal)",
                    "SHL-2026-11", LocalDate.now().plusMonths(6), 175, 118.0, "Bone health tablets, factory sealed");

            ExchangeListing l32 = createListing(PHARM3_ID, PHARM3_NAME, "B-Complex + Zinc Capsules",
                    "BCZ-2026-12", LocalDate.now().plusMonths(8), 210, 44.0, "Immunity supplement stock");

            ExchangeListing l33 = createListing(PHARM3_ID, PHARM3_NAME, "Mupirocin Ointment 5g",
                    "MUP-2026-09", LocalDate.now().plusMonths(4), 55, 124.0, "Topical antibacterial ointment");

            ExchangeListing l34 = createListing(PHARM2_ID, PHARM2_NAME, "Clotrimazole Cream 15g",
                    "CLT-2026-10", LocalDate.now().plusMonths(5), 80, 68.0, "Antifungal dermatology surplus");

            // Pre-populate realistic cross-pharmacy exchange interactions
            // (For PHARM-001: 6 Incoming requests, 5 Outgoing requests, 3 Active Transfers)
            try {
                // --- INCOMING TO PHARM-001 (4 Pending + 2 Approved) ---
                submitRequest(l4.getListingId(), PHARM2_ID, PHARM2_NAME,
                        15, 165.0, "Urgent requirement for local clinic prescription");

                submitRequest(l3.getListingId(), PHARM3_ID, PHARM3_NAME,
                        20, 62.0, "OPD restocking for bacterial infection cases");

                submitRequest(l7.getListingId(), PHARM2_ID, PHARM2_NAME,
                        12, 92.0, "Post-surgical pain management requirement");

                submitRequest(l10.getListingId(), PHARM3_ID, PHARM3_NAME,
                        25, 78.0, "Cardiac ward monthly refill request");

                ExchangeRequest incApproved1 = submitRequest(l1.getListingId(), PHARM2_ID, PHARM2_NAME,
                        20, 85.0, "Urgent pediatric ward antibiotic requirement");
                StockTransfer trfInc1 = approveRequest(incApproved1.getRequestId(), PHARM1_ID);
                updateTransferStatus(trfInc1.getTransferId(), StockTransfer.TransferStatus.DISPATCHED);

                ExchangeRequest incApproved2 = submitRequest(l8.getListingId(), PHARM3_ID, PHARM3_NAME,
                        30, 42.0, "Routine restocking for diabetes clinic");
                StockTransfer trfInc2 = approveRequest(incApproved2.getRequestId(), PHARM1_ID);
                updateTransferStatus(trfInc2.getTransferId(), StockTransfer.TransferStatus.DELIVERED);

                // --- OUTGOING FROM PHARM-001 (4 Pending + 1 Approved) ---
                submitRequest(l16.getListingId(), PHARM1_ID, PHARM1_NAME,
                        25, 108.0, "Prescription demand from Metro City outpatient branch");

                submitRequest(l2.getListingId(), PHARM1_ID, PHARM1_NAME,
                        15, 115.0, "Short-term respiratory ward antibiotic backup");

                submitRequest(l13.getListingId(), PHARM1_ID, PHARM1_NAME,
                        30, 72.0, "Gastro OPD bulk refill request");

                submitRequest(l25.getListingId(), PHARM1_ID, PHARM1_NAME,
                        20, 64.0, "Hypertension clinic weekly replenishment");

                ExchangeRequest outApproved1 = submitRequest(l18.getListingId(), PHARM1_ID, PHARM1_NAME,
                        10, 275.0, "Emergency asthma inhaler stock request");
                StockTransfer trfOut1 = approveRequest(outApproved1.getRequestId(), PHARM2_ID);
                updateTransferStatus(trfOut1.getTransferId(), StockTransfer.TransferStatus.DISPATCHED);

                // --- CROSS-PHARMACY (PHARM-002 <-> PHARM-003) ---
                ExchangeRequest cross1 = submitRequest(l5.getListingId(), PHARM3_ID, PHARM3_NAME,
                        50, 28.0, "Seasonal restocking for Green Valley dispensary");
                StockTransfer trfCross1 = approveRequest(cross1.getRequestId(), PHARM2_ID);
                updateTransferStatus(trfCross1.getTransferId(), StockTransfer.TransferStatus.DISPATCHED);

                ExchangeRequest cross2 = submitRequest(l20.getListingId(), PHARM2_ID, PHARM2_NAME,
                        15, 112.0, "Pediatric ward antibiotic stock transfer");
                StockTransfer trfCross2 = approveRequest(cross2.getRequestId(), PHARM3_ID);
                updateTransferStatus(trfCross2.getTransferId(), StockTransfer.TransferStatus.DELIVERED);
            } catch (Exception ignored) {
            }
        } finally {
            suppressEvents = false;
        }
    }
    public ExchangeListing createListing(String sellerPharmacyId, String sellerPharmacyName,
                                         String medicineName, String batchNumber,
                                         LocalDate expiryDate, int totalQuantity,
                                         double unitPrice, String notes) {
        if (totalQuantity <= 0) {
            throw new IllegalArgumentException("Total quantity must be greater than zero.");
        }
        if (unitPrice < 0) {
            throw new IllegalArgumentException("Unit price cannot be negative.");
        }

        String listingId = "LST-" + listingIdGenerator.incrementAndGet();
        ExchangeListing listing = new ExchangeListing(
                listingId, sellerPharmacyId, sellerPharmacyName,
                medicineName, batchNumber, expiryDate,
                totalQuantity, unitPrice, notes
        );

        exchangeRepository.saveListing(listing);
        if (!suppressEvents) {
            eventProducer.publishListingCreated(listing);
        }

        System.out.printf("[EXCHANGE-SERVICE] Created listing %s for %s (%d units)%n",
                listingId, medicineName, totalQuantity);
        return listing;
    }

    public List<ExchangeListing> getAllActiveListings() {
        return exchangeRepository.findActiveListings();
    }

    public List<ExchangeListing> getAllListings() {
        return exchangeRepository.findAllListings();
    }

    public List<ExchangeListing> getListingsByPharmacy(String pharmacyId) {
        return exchangeRepository.findListingsByPharmacy(pharmacyId);
    }

    public List<ExchangeListing> searchListings(String query) {
        return exchangeRepository.searchListings(query);
    }

    public ExchangeListing getListingById(String listingId) {
        return exchangeRepository.findListingById(listingId);
    }

    public boolean cancelListing(String listingId, String sellerPharmacyId) {
        ExchangeListing listing = exchangeRepository.findListingById(listingId);
        if (listing == null) {
            return false;
        }

        synchronized (listing) {
            if (!listing.getSellerPharmacyId().equalsIgnoreCase(sellerPharmacyId)) {
                throw new IllegalStateException("Only the seller pharmacy can cancel this listing.");
            }
            if (listing.getReservedQuantity() > 0) {
                throw new IllegalStateException("Cannot cancel listing with active reserved quantity. Resolve pending requests first.");
            }
            listing.setStatus(ExchangeListing.ListingStatus.CANCELLED);
            exchangeRepository.updateListing(listing);
            if (!suppressEvents) {
                eventProducer.publishListingCancelled(listing);
            }
            return true;
        }
    }

    // ==========================================
    // REQUEST OPERATIONS & CONCURRENT RESERVATION
    // ==========================================

    /**
     * Submits an exchange request for a listing.
     * MULTITHREADING CORE: Uses intrinsic synchronization on the listing instance to coordinate
     * atomic reservation of stock, preventing race conditions and overselling.
     */
    public ExchangeRequest submitRequest(String listingId, String requesterPharmacyId,
                                         String requesterPharmacyName, int requestedQuantity,
                                         double offeredPrice, String message) {
        if (requestedQuantity <= 0) {
            throw new IllegalArgumentException("Requested quantity must be positive.");
        }

        ExchangeListing listing = exchangeRepository.findListingById(listingId);
        if (listing == null) {
            throw new IllegalArgumentException("Listing not found: " + listingId);
        }

        if (listing.getSellerPharmacyId().equalsIgnoreCase(requesterPharmacyId)) {
            throw new IllegalArgumentException("A pharmacy cannot request stock from its own listing.");
        }

        // CRITICAL SECTION: Synchronized on the listing monitor
        synchronized (listing) {
            System.out.printf("[CONCURRENCY] [%s] Attempting to reserve %d units from listing %s (Available: %d)...%n",
                    Thread.currentThread().getName(), requestedQuantity, listingId, listing.getAvailableQuantity());

            boolean reserved = listing.tryReserve(requestedQuantity);
            if (!reserved) {
                System.out.printf("[CONCURRENCY] [%s] REJECTED: Insufficient stock for listing %s (Available: %d, Requested: %d)%n",
                        Thread.currentThread().getName(), listingId, listing.getAvailableQuantity(), requestedQuantity);
                throw new IllegalStateException(String.format(
                        "Cannot reserve %d units. Only %d units available for listing %s.",
                        requestedQuantity, listing.getAvailableQuantity(), listingId));
            }

            // Stock reserved atomically! Persist updated listing + new request transactionally
            String requestId = "REQ-" + requestIdGenerator.incrementAndGet();
            ExchangeRequest request = new ExchangeRequest(
                    requestId, listingId, requesterPharmacyId, requesterPharmacyName,
                    listing.getSellerPharmacyId(), listing.getMedicineName(),
                    requestedQuantity, offeredPrice, message
            );

            exchangeRepository.updateListingAndRequest(listing, request);

            // Notify via event producer
            if (!suppressEvents) {
                eventProducer.publishStockReserved(listingId, requesterPharmacyId, listing.getSellerPharmacyId(),
                        requestedQuantity, listing.getMedicineName());
                eventProducer.publishRequestSubmitted(request);
            }

            System.out.printf("[CONCURRENCY] [%s] SUCCESS: Reserved %d units. New Available: %d%n",
                    Thread.currentThread().getName(), requestedQuantity, listing.getAvailableQuantity());

            return request;
        }
    }

    /**
     * Approves a pending request, committing reservation and generating a StockTransfer.
     */
    public StockTransfer approveRequest(String requestId, String sellerPharmacyId) {
        ExchangeRequest request = exchangeRepository.findRequestById(requestId);
        if (request == null) {
            throw new IllegalArgumentException("Request not found: " + requestId);
        }

        if (!request.getSellerPharmacyId().equalsIgnoreCase(sellerPharmacyId)) {
            throw new IllegalStateException("Only the seller pharmacy can approve this request.");
        }

        if (request.getStatus() != ExchangeRequest.RequestStatus.PENDING) {
            throw new IllegalStateException("Only PENDING requests can be approved. Current status: " + request.getStatus());
        }

        ExchangeListing listing = exchangeRepository.findListingById(request.getListingId());
        if (listing == null) {
            throw new IllegalStateException("Associated listing not found: " + request.getListingId());
        }

        synchronized (listing) {
            request.setStatus(ExchangeRequest.RequestStatus.APPROVED);
            exchangeRepository.updateRequest(request);

            String transferId = "TRF-" + transferIdGenerator.incrementAndGet();
            StockTransfer transfer = new StockTransfer(
                    transferId, request.getRequestId(), listing.getListingId(),
                    listing.getSellerPharmacyId(), listing.getSellerPharmacyName(),
                    request.getRequesterPharmacyId(), request.getRequesterPharmacyName(),
                    listing.getMedicineName(), listing.getBatchNumber(),
                    request.getRequestedQuantity(), request.getTotalAmount()
            );

            exchangeRepository.saveTransfer(transfer);

            if (!suppressEvents) {
                eventProducer.publishRequestApproved(request);
            }

            System.out.printf("[EXCHANGE-SERVICE] Request %s APPROVED. Initiated Transfer %s.%n",
                    requestId, transferId);
            return transfer;
        }
    }

    /**
     * Rejects a pending request and atomically releases the reserved quantity back to the listing.
     */
    public void rejectRequest(String requestId, String sellerPharmacyId, String reason) {
        ExchangeRequest request = exchangeRepository.findRequestById(requestId);
        if (request == null) {
            throw new IllegalArgumentException("Request not found: " + requestId);
        }

        if (!request.getSellerPharmacyId().equalsIgnoreCase(sellerPharmacyId)) {
            throw new IllegalStateException("Only the seller pharmacy can reject this request.");
        }

        if (request.getStatus() != ExchangeRequest.RequestStatus.PENDING) {
            throw new IllegalStateException("Only PENDING requests can be rejected.");
        }

        ExchangeListing listing = exchangeRepository.findListingById(request.getListingId());
        if (listing == null) {
            throw new IllegalStateException("Associated listing not found: " + request.getListingId());
        }

        synchronized (listing) {
            listing.releaseReservation(request.getRequestedQuantity());
            request.setStatus(ExchangeRequest.RequestStatus.REJECTED);
            exchangeRepository.updateListingAndRequest(listing, request);

            if (!suppressEvents) {
                eventProducer.publishStockReleased(listing.getListingId(), request.getRequesterPharmacyId(),
                        listing.getSellerPharmacyId(), request.getRequestedQuantity(), listing.getMedicineName());
                eventProducer.publishRequestRejected(request, reason);
            }

            System.out.printf("[EXCHANGE-SERVICE] Request %s REJECTED. Released %d units back to listing %s.%n",
                    requestId, request.getRequestedQuantity(), listing.getListingId());
        }
    }

    /**
     * Cancels an outgoing pending request and releases reserved stock.
     */
    public void cancelRequest(String requestId, String requesterPharmacyId) {
        ExchangeRequest request = exchangeRepository.findRequestById(requestId);
        if (request == null) {
            throw new IllegalArgumentException("Request not found: " + requestId);
        }

        if (!request.getRequesterPharmacyId().equalsIgnoreCase(requesterPharmacyId)) {
            throw new IllegalStateException("Only the requester pharmacy can cancel this request.");
        }

        if (request.getStatus() != ExchangeRequest.RequestStatus.PENDING) {
            throw new IllegalStateException("Only PENDING requests can be cancelled.");
        }

        ExchangeListing listing = exchangeRepository.findListingById(request.getListingId());
        if (listing == null) {
            throw new IllegalStateException("Associated listing not found: " + request.getListingId());
        }

        synchronized (listing) {
            listing.releaseReservation(request.getRequestedQuantity());
            request.setStatus(ExchangeRequest.RequestStatus.CANCELLED);
            exchangeRepository.updateListingAndRequest(listing, request);

            if (!suppressEvents) {
                eventProducer.publishStockReleased(listing.getListingId(), requesterPharmacyId,
                        listing.getSellerPharmacyId(), request.getRequestedQuantity(), listing.getMedicineName());
            }
        }
    }

    public List<ExchangeRequest> getRequestsForSeller(String sellerPharmacyId) {
        return exchangeRepository.findRequestsForSeller(sellerPharmacyId);
    }

    public List<ExchangeRequest> getRequestsByRequester(String requesterPharmacyId) {
        return exchangeRepository.findRequestsByRequester(requesterPharmacyId);
    }

    public List<ExchangeRequest> getAllRequests() {
        return exchangeRepository.findAllRequests();
    }

    // ==========================================
    // TRANSFER OPERATIONS
    // ==========================================

    public void updateTransferStatus(String transferId, StockTransfer.TransferStatus newStatus) {
        StockTransfer transfer = exchangeRepository.findTransferById(transferId);
        if (transfer == null) {
            throw new IllegalArgumentException("Transfer not found: " + transferId);
        }

        if (transfer.getStatus() == newStatus) {
            return;
        }
        transfer.setStatus(newStatus);
        exchangeRepository.updateTransfer(transfer);

        if (newStatus == StockTransfer.TransferStatus.VERIFIED) {
            // Finalize permanent stock deduction
            ExchangeListing listing = exchangeRepository.findListingById(transfer.getListingId());
            if (listing != null) {
                synchronized (listing) {
                    listing.completeTransfer(transfer.getQuantity());
                    exchangeRepository.updateListing(listing);
                }
            }
            if (!suppressEvents) {
                eventProducer.publishTransferCompleted(transfer);
            }
        } else if (newStatus == StockTransfer.TransferStatus.DISPATCHED && !suppressEvents) {
            eventProducer.publishTransferDispatched(transfer);
        }
    }

    public List<StockTransfer> getTransfersForPharmacy(String pharmacyId) {
        return exchangeRepository.findTransfersByPharmacy(pharmacyId);
    }

    public List<StockTransfer> getAllTransfers() {
        return exchangeRepository.findAllTransfers();
    }

    // ==========================================
    // MULTITHREADING DEMONSTRATION SUITE
    // ==========================================

    /**
     * Spawns multiple concurrent threads attempting to reserve stock from the same listing.
     * Demonstrates that synchronized stock reservation prevents overselling and guarantees atomicity.
     */
    public String runConcurrentReservationTest(String listingId, int threadCount, int quantityPerThread) throws InterruptedException {
        ExchangeListing listing = exchangeRepository.findListingById(listingId);
        if (listing == null) {
            throw new IllegalArgumentException("Listing not found: " + listingId);
        }

        int initialAvailable = listing.getAvailableQuantity();
        System.out.printf("%n=== STARTING CONCURRENT RESERVATION TEST ===%n");
        System.out.printf("Listing: %s | Total Available: %d units | Threads: %d | Qty per Thread: %d%n",
                listingId, initialAvailable, threadCount, quantityPerThread);

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch finishLatch = new CountDownLatch(threadCount);

        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger failCount = new AtomicInteger(0);
        List<String> logs = Collections.synchronizedList(new ArrayList<>());

        for (int i = 1; i <= threadCount; i++) {
            final int pharmacyIndex = i;
            executor.submit(() -> {
                String pharmacyId = "PHARM-TEST-" + pharmacyIndex;
                String pharmacyName = "Test Pharmacy " + pharmacyIndex;
                try {
                    startLatch.await();
                    submitRequest(listingId, pharmacyId, pharmacyName, quantityPerThread,
                            listing.getUnitPrice(), "Concurrent automated test request");
                    successCount.incrementAndGet();
                    logs.add(String.format("Thread [%s]: Successfully reserved %d units.",
                            Thread.currentThread().getName(), quantityPerThread));
                } catch (Exception e) {
                    failCount.incrementAndGet();
                    logs.add(String.format("Thread [%s]: Reservation failed (%s).",
                            Thread.currentThread().getName(), e.getMessage()));
                } finally {
                    finishLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        finishLatch.await(5, TimeUnit.SECONDS);
        executor.shutdown();

        int finalAvailable = listing.getAvailableQuantity();
        int finalReserved = listing.getReservedQuantity();

        StringBuilder report = new StringBuilder();
        report.append(String.format("=== CONCURRENCY TEST SUMMARY ===%n"));
        report.append(String.format("Initial Available: %d units%n", initialAvailable));
        report.append(String.format("Threads Run: %d (Requested %d units each)%n", threadCount, quantityPerThread));
        report.append(String.format("Successful Reservations: %d%n", successCount.get()));
        report.append(String.format("Failed / Prevented Reservations: %d%n", failCount.get()));
        report.append(String.format("Final Reserved: %d units%n", finalReserved));
        report.append(String.format("Final Available: %d units%n", finalAvailable));
        report.append(String.format("Consistency Check: %s (No overselling detected)%n",
                (finalAvailable >= 0 && (finalReserved + finalAvailable == listing.getTotalQuantity())) ? "PASSED [OK]" : "FAILED [INCONSISTENT]"));

        System.out.println(report);
        return report.toString();
    }

    // ==========================================
    // STREAM API & COLLECTORS ANALYTICS (UNIT 5)
    // ==========================================

    /**
     * Groups active/available listings by seller pharmacy and summarizes available stock valuation.
     */
    public Map<String, DoubleSummaryStatistics> getSellerValuationSummary() {
        return getAllListings().stream()
                .filter(l -> l.getStatus() == ExchangeListing.ListingStatus.AVAILABLE)
                .collect(Collectors.groupingBy(
                        ExchangeListing::getSellerPharmacyName,
                        Collectors.summarizingDouble(l -> l.getAvailableQuantity() * l.getUnitPrice())
                ));
    }

    /**
     * Partitions all listings into those with remaining available units (true) and exhausted/closed ones (false).
     */
    public Map<Boolean, List<ExchangeListing>> partitionListingsByAvailability() {
        return getAllListings().stream()
                .collect(Collectors.partitioningBy(l -> l.getAvailableQuantity() > 0));
    }

    /**
     * Computes total monetary value of all available units across the marketplace using Stream reduction.
     */
    public double getTotalAvailableMarketValue() {
        return getAllListings().stream()
                .filter(l -> l.getStatus() == ExchangeListing.ListingStatus.AVAILABLE)
                .map(l -> l.getAvailableQuantity() * l.getUnitPrice())
                .reduce(0.0, Double::sum);
    }

    /**
     * Builds a formatted analytics report using Streams, sorted FEFO priorities, and Collectors.joining.
     */
    public String buildMarketplaceAnalyticsReport() {
        List<ExchangeListing> all = getAllListings();
        Map<String, DoubleSummaryStatistics> bySeller = getSellerValuationSummary();
        Map<Boolean, List<ExchangeListing>> partitioned = partitionListingsByAvailability();
        double totalMarketValue = getTotalAvailableMarketValue();

        String soonestExpiring = all.stream()
                .filter(l -> l.getStatus() == ExchangeListing.ListingStatus.AVAILABLE && l.getAvailableQuantity() > 0)
                .sorted()
                .limit(3)
                .map(l -> String.format("  • %s (%s) — Exp: %s | Avail: %d units",
                        l.getMedicineName(), l.getBatchNumber(), l.getExpiryDate(), l.getAvailableQuantity()))
                .collect(Collectors.joining("\n"));

        String sellerBreakdown = bySeller.entrySet().stream()
                .sorted(Map.Entry.<String, DoubleSummaryStatistics>comparingByValue(
                        Comparator.comparingDouble(DoubleSummaryStatistics::getSum)).reversed())
                .map(e -> String.format("  • %s: %d active listings | Total Value: ₹%.2f | Avg Listing: ₹%.2f",
                        e.getKey(), e.getValue().getCount(), e.getValue().getSum(), e.getValue().getAverage()))
                .collect(Collectors.joining("\n"));

        return String.format(
                "Total Listings: %d (Available: %d | Exhausted/Closed: %d)%n" +
                "Total Available Market Value: ₹%.2f%n%n" +
                "Seller Breakdown (Collectors.groupingBy):%n%s%n%n" +
                "Top 3 Priority FEFO Batches (Earliest Expiry):%n%s",
                all.size(),
                partitioned.getOrDefault(true, List.of()).size(),
                partitioned.getOrDefault(false, List.of()).size(),
                totalMarketValue,
                sellerBreakdown.isEmpty() ? "  (None)" : sellerBreakdown,
                soonestExpiring.isEmpty() ? "  (None)" : soonestExpiring
        );
    }

    // ==========================================
    // FILE HANDLING & GENERIC CSV CODEC (UNIT 5)
    // ==========================================

    private CsvCodec<ExchangeListing> createListingCsvCodec(String defaultSellerId, String defaultSellerName) {
        return new CsvCodec<>(
                l -> new String[]{
                        l.getListingId(),
                        l.getSellerPharmacyId(),
                        l.getSellerPharmacyName(),
                        l.getMedicineName(),
                        l.getBatchNumber(),
                        l.getExpiryDate().toString(),
                        String.valueOf(l.getTotalQuantity()),
                        String.valueOf(l.getReservedQuantity()),
                        String.valueOf(l.getAvailableQuantity()),
                        String.format(Locale.US, "%.2f", l.getUnitPrice()),
                        l.getStatus().name(),
                        l.getNotes() != null ? l.getNotes() : ""
                },
                fields -> {
                    if (fields.length < 5) {
                        throw new IllegalArgumentException("Expected at least 5 CSV columns: medicineName,batchNumber,expiryDate(YYYY-MM-DD),quantity,unitPrice[,notes]");
                    }
                    // Supports both compact 5-6 column import template and 12-column exported marketplace CSV
                    int offset = fields.length >= 10 ? 3 : 0;
                    String medName = fields[offset].trim();
                    String batch = fields[offset + 1].trim();
                    LocalDate expiry = LocalDate.parse(fields[offset + 2].trim());
                    int qty = Integer.parseInt(fields[offset + 3].trim());
                    double price = Double.parseDouble(fields[offset + (offset > 0 ? 6 : 4)].trim());
                    String notes = "";
                    if (offset > 0 && fields.length > 11) {
                        notes = fields[11].trim();
                    } else if (offset == 0 && fields.length > 5) {
                        notes = fields[5].trim();
                    }
                    if (medName.isEmpty() || batch.isEmpty()) {
                        throw new IllegalArgumentException("Medicine name and batch number are required");
                    }
                    return new ExchangeListing(
                            "IMPORT-PENDING", defaultSellerId, defaultSellerName,
                            medName, batch, expiry, qty, price, notes
                    );
                },
                l -> l.getTotalQuantity() > 0 && l.getUnitPrice() >= 0 && l.getExpiryDate() != null
        );
    }

    public int exportListingsToCsv(File file) throws IOException {
        String[] headers = {
                "Listing ID", "Seller ID", "Seller Name", "Medicine Name",
                "Batch Number", "Expiry Date", "Total Qty", "Reserved Qty",
                "Available Qty", "Unit Price", "Status", "Notes"
        };
        CsvCodec<ExchangeListing> codec = createListingCsvCodec("", "");
        return codec.exportToFile(file, headers, getAllListings());
    }

    public CsvCodec.ImportResult<ExchangeListing> importListingsFromCsv(
            File file, String sellerPharmacyId, String sellerPharmacyName) throws IOException {
        CsvCodec<ExchangeListing> codec = createListingCsvCodec(sellerPharmacyId, sellerPharmacyName);
        List<ExchangeListing> parsed = new ArrayList<>();
        CsvCodec.ImportResult<ExchangeListing> rawResult = codec.importFromFile(file, true, parsed);

        List<ExchangeListing> published = new ArrayList<>();
        List<String> errors = new ArrayList<>(rawResult.getErrors());

        for (ExchangeListing template : parsed) {
            boolean duplicateActive = getAllListings().stream().anyMatch(existing ->
                    existing.getStatus() != ExchangeListing.ListingStatus.CANCELLED
                    && existing.getStatus() != ExchangeListing.ListingStatus.COMPLETED
                    && existing.getSellerPharmacyId().equalsIgnoreCase(sellerPharmacyId)
                    && existing.getBatchNumber().equalsIgnoreCase(template.getBatchNumber()));
            if (duplicateActive) {
                errors.add("Skipped duplicate batch '" + template.getBatchNumber()
                        + "' (" + template.getMedicineName() + "): already active for this pharmacy");
                continue;
            }
            try {
                ExchangeListing created = createListing(
                        sellerPharmacyId,
                        sellerPharmacyName,
                        template.getMedicineName(),
                        template.getBatchNumber(),
                        template.getExpiryDate(),
                        template.getTotalQuantity(),
                        template.getUnitPrice(),
                        template.getNotes()
                );
                published.add(created);
            } catch (Exception ex) {
                errors.add("Publish error for " + template.getMedicineName() + ": " + ex.getMessage());
            }
        }
        return new CsvCodec.ImportResult<>(published, errors);
    }

    public int exportTransfersToCsv(File file, String pharmacyId) throws IOException {
        String[] headers = {
                "Transfer ID", "Request ID", "Listing ID", "Source Pharmacy",
                "Destination Pharmacy", "Medicine", "Batch", "Quantity",
                "Total Price", "Status", "Tracking Number"
        };
        CsvCodec<StockTransfer> transferCodec = new CsvCodec<>(
                t -> new String[]{
                        t.getTransferId(),
                        t.getRequestId(),
                        t.getListingId(),
                        t.getSourcePharmacyName(),
                        t.getDestinationPharmacyName(),
                        t.getMedicineName(),
                        t.getBatchNumber(),
                        String.valueOf(t.getQuantity()),
                        String.format(Locale.US, "%.2f", t.getTotalPrice()),
                        t.getStatus().name(),
                        t.getTrackingNumber() != null ? t.getTrackingNumber() : ""
                },
                fields -> {
                    throw new UnsupportedOperationException("Transfer CSV import is not enabled");
                }
        );
        return transferCodec.exportToFile(file, headers, getTransfersForPharmacy(pharmacyId));
    }
}
