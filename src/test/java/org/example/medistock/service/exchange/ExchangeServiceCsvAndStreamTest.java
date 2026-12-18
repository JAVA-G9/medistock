package org.example.medistock.service.exchange;

import org.example.medistock.concurrency.EventProducer;
import org.example.medistock.model.ExchangeListing;
import org.example.medistock.model.ExchangeRequest;
import org.example.medistock.model.StockTransfer;
import org.example.medistock.repository.exchange.InMemoryExchangeRepository;
import org.example.medistock.util.CsvCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.DoubleSummaryStatistics;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests covering CHO Unit 2 (Comparable FEFO ordering), Unit 5 (Generics CsvCodec,
 * BufferedReader/BufferedWriter File I/O, Stream API Collectors groupingBy/partitioningBy/reduce).
 */
public class ExchangeServiceCsvAndStreamTest {

    private ExchangeService exchangeService;

    @BeforeEach
    public void setUp() {
        exchangeService = new ExchangeService(new InMemoryExchangeRepository(false), new EventProducer());
    }

    @Test
    @DisplayName("Export listings to CSV and re-import via generic CsvCodec preserves valid rows and reports errors")
    public void testCsvExportAndImportRoundtrip(@TempDir Path tempDir) throws Exception {
        File exportFile = tempDir.resolve("listings_export.csv").toFile();
        int exported = exchangeService.exportListingsToCsv(exportFile);
        assertTrue(exported >= 18, "Sample listings should be exported");
        assertTrue(exportFile.exists() && exportFile.length() > 0);

        File importFile = tempDir.resolve("listings_import.csv").toFile();
        try (BufferedWriter writer = new BufferedWriter(new FileWriter(importFile, StandardCharsets.UTF_8))) {
            writer.write("Medicine,Batch,ExpiryDate,Quantity,UnitPrice,Notes");
            writer.newLine();
            writer.write("Doxycycline 100mg,DOX-2027-01," + LocalDate.now().plusMonths(4) + ",80,65.50,\"Surplus strip, cold stored\"");
            writer.newLine();
            writer.write("InvalidRow,BAD-01,not-a-date,50,10.0,Broken date");
            writer.newLine();
        }

        int countBefore = exchangeService.getAllListings().size();
        CsvCodec.ImportResult<ExchangeListing> result = exchangeService.importListingsFromCsv(
                importFile, "PHARM-IMPORT", "Imported Care Pharmacy");

        assertEquals(1, result.getImportedCount(), "Should import 1 valid row");
        assertEquals(1, result.getErrorCount(), "Should record 1 validation error for malformed date");
        assertEquals(countBefore + 1, exchangeService.getAllListings().size());

        ExchangeListing importedListing = result.getImportedItems().get(0);
        assertEquals("Doxycycline 100mg", importedListing.getMedicineName());
        assertEquals("Surplus strip, cold stored", importedListing.getNotes());
        assertEquals(80, importedListing.getTotalQuantity());

        // Re-importing the exact same CSV for the same pharmacy must skip duplicates
        CsvCodec.ImportResult<ExchangeListing> duplicateRun = exchangeService.importListingsFromCsv(
                importFile, "PHARM-IMPORT", "Imported Care Pharmacy");
        assertEquals(0, duplicateRun.getImportedCount(), "Duplicate active batch should not be re-imported");
        assertEquals(2, duplicateRun.getErrorCount(), "Duplicate batch + broken row should both be reported");
    }

    @Test
    @DisplayName("Export transfers to CSV writes pharmacy transfer records cleanly")
    public void testExportTransfersToCsv(@TempDir Path tempDir) throws Exception {
        File transferFile = tempDir.resolve("transfers.csv").toFile();
        int count = exchangeService.exportTransfersToCsv(transferFile, "PHARM-001");
        assertTrue(count >= 1, "PHARM-001 has seeded transfers");
        assertTrue(transferFile.exists() && transferFile.length() > 0);
    }

    @Test
    @DisplayName("Stream Collectors summarize seller valuation and partition availability accurately")
    public void testStreamCollectorsAnalyticsAndFefoSorting() {
        Map<String, DoubleSummaryStatistics> summary = exchangeService.getSellerValuationSummary();
        assertFalse(summary.isEmpty(), "Seller summary should not be empty");
        assertTrue(summary.containsKey("Apex Care Pharmacy (Metro City)"));

        double totalValue = exchangeService.getTotalAvailableMarketValue();
        double summedFromGroups = summary.values().stream()
                .mapToDouble(DoubleSummaryStatistics::getSum)
                .sum();
        assertEquals(totalValue, summedFromGroups, 0.01, "Reduced market value should equal sum of seller groups");

        Map<Boolean, List<ExchangeListing>> partitioned = exchangeService.partitionListingsByAvailability();
        assertFalse(partitioned.get(true).isEmpty());

        // Verify Comparable FEFO ordering (earliest expiry date first)
        List<ExchangeListing> active = exchangeService.getAllActiveListings();
        for (int i = 1; i < active.size(); i++) {
            assertTrue(active.get(i - 1).getExpiryDate().compareTo(active.get(i).getExpiryDate()) <= 0,
                    "Listings should be naturally ordered by earliest expiryDate (FEFO)");
        }
    }

    @Test
    @DisplayName("Pre-populated repository skips sample seed and advances ID generators past max DB IDs")
    public void testHydratedRepositorySkipsSeedAndAdvancesIdGenerators() {
        InMemoryExchangeRepository preloadedRepo = new InMemoryExchangeRepository(false);
        ExchangeListing existingListing = new ExchangeListing(
                "LST-1042", "PHARM-001", "Apex Care", "Ciprofloxacin 500mg",
                "CIP-DB-01", LocalDate.now().plusMonths(4), 100, 60.0, "Loaded from DB"
        );
        preloadedRepo.saveListing(existingListing);
        preloadedRepo.saveRequest(new ExchangeRequest(
                "REQ-5020", "LST-1042", "PHARM-002", "City Health", "PHARM-001",
                "Ciprofloxacin 500mg", 10, 60.0, "Existing DB request"
        ));
        preloadedRepo.saveTransfer(new StockTransfer(
                "TRF-8015", "REQ-5020", "LST-1042", "PHARM-001", "Apex Care",
                "PHARM-002", "City Health", "Ciprofloxacin 500mg", "CIP-DB-01", 10, 600.0
        ));

        ExchangeService hydratedService = new ExchangeService(preloadedRepo, new EventProducer());

        // Must NOT overwrite DB with 18 sample items
        assertEquals(1, hydratedService.getAllListings().size());

        // New IDs must advance past max existing IDs
        ExchangeListing nextListing = hydratedService.createListing(
                "PHARM-002", "City Health", "Ibuprofen 400mg", "IBU-NEW-01",
                LocalDate.now().plusMonths(6), 50, 35.0, "Freshly published"
        );
        assertEquals("LST-1043", nextListing.getListingId());

        ExchangeRequest nextReq = hydratedService.submitRequest(
                "LST-1043", "PHARM-001", "Apex Care", 5, 35.0, "New request"
        );
        assertEquals("REQ-5021", nextReq.getRequestId());

        StockTransfer nextTrf = hydratedService.approveRequest("REQ-5021", "PHARM-002");
        assertEquals("TRF-8016", nextTrf.getTransferId());
    }
}
