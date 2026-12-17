package org.example.medistock.util;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Generic CSV serializer/deserializer for model records.
 * Demonstrates custom Java Generics (<T>, bounded wildcards) combined with
 * try-with-resources BufferedReader/BufferedWriter File I/O and Functional Interfaces.
 * Owned by Member 3 (Stock Exchange & Requests).
 *
 * @param <T> domain record type handled by this codec
 */
public class CsvCodec<T> {

    private final Function<T, String[]> encoder;
    private final Function<String[], T> decoder;
    private final Predicate<T> validator;

    public CsvCodec(Function<T, String[]> encoder, Function<String[], T> decoder) {
        this(encoder, decoder, item -> true);
    }

    public CsvCodec(Function<T, String[]> encoder, Function<String[], T> decoder, Predicate<T> validator) {
        this.encoder = Objects.requireNonNull(encoder, "encoder must not be null");
        this.decoder = Objects.requireNonNull(decoder, "decoder must not be null");
        this.validator = validator != null ? validator : item -> true;
    }

    /**
     * Generic result wrapper capturing imported records and row-level validation errors.
     */
    public static class ImportResult<R> {
        private final List<R> importedItems;
        private final List<String> errors;

        public ImportResult(List<R> importedItems, List<String> errors) {
            this.importedItems = Collections.unmodifiableList(new ArrayList<>(importedItems));
            this.errors = Collections.unmodifiableList(new ArrayList<>(errors));
        }

        public List<R> getImportedItems() {
            return importedItems;
        }

        public List<String> getErrors() {
            return errors;
        }

        public int getImportedCount() {
            return importedItems.size();
        }

        public int getErrorCount() {
            return errors.size();
        }
    }

    /**
     * Exports a collection of items to a CSV file using BufferedWriter with try-with-resources.
     * Uses upper-bounded wildcard (? extends T) to accept subtypes safely.
     */
    public int exportToFile(File file, String[] headers, List<? extends T> items) throws IOException {
        Objects.requireNonNull(file, "Target CSV file must not be null");
        int count = 0;

        try (BufferedWriter writer = new BufferedWriter(new FileWriter(file, StandardCharsets.UTF_8))) {
            if (headers != null && headers.length > 0) {
                writer.write(formatCsvRow(headers));
                writer.newLine();
            }

            if (items != null) {
                for (T item : items) {
                    if (item == null) continue;
                    writer.write(formatCsvRow(encoder.apply(item)));
                    writer.newLine();
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * Imports items from a CSV file using BufferedReader with try-with-resources.
     * Uses lower-bounded wildcard (? super T) when populating a caller-supplied collection.
     */
    public ImportResult<T> importFromFile(File file, boolean skipHeader, List<? super T> target) throws IOException {
        Objects.requireNonNull(file, "Source CSV file must not be null");
        List<T> imported = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        try (BufferedReader reader = new BufferedReader(new FileReader(file, StandardCharsets.UTF_8))) {
            String line;
            int lineNumber = 0;

            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (line.trim().isEmpty()) {
                    continue;
                }
                if (skipHeader && lineNumber == 1) {
                    continue;
                }

                try {
                    String[] fields = parseCsvRow(line);
                    T item = decoder.apply(fields);
                    if (item == null || !validator.test(item)) {
                        throw new IllegalArgumentException("Record failed validation checks");
                    }
                    imported.add(item);
                    if (target != null) {
                        target.add(item);
                    }
                } catch (Exception ex) {
                    errors.add("Line " + lineNumber + ": " + ex.getMessage());
                }
            }
        }

        return new ImportResult<>(imported, errors);
    }

    public static String formatCsvRow(String[] fields) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < fields.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(escapeField(fields[i]));
        }
        return sb.toString();
    }

    private static String escapeField(String value) {
        if (value == null) {
            return "";
        }
        boolean needsQuotes = value.contains(",") || value.contains("\"")
                || value.contains("\n") || value.contains("\r");
        if (needsQuotes) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    public static String[] parseCsvRow(String line) {
        List<String> values = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean insideQuotes = false;

        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (insideQuotes && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    current.append('"');
                    i++;
                } else {
                    insideQuotes = !insideQuotes;
                }
            } else if (ch == ',' && !insideQuotes) {
                values.add(current.toString().trim());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        values.add(current.toString().trim());
        return values.toArray(new String[0]);
    }
}
