
package org.example.medistock.util;

import java.io.*;
import java.util.ArrayList;
import java.util.List;

public class InventoryCsvHandler {

    public static List<String[]> readCSV(File file) throws IOException {

        List<String[]> rows = new ArrayList<>();

        try (BufferedReader reader =
                     new BufferedReader(new FileReader(file))) {

            String line;

            while ((line = reader.readLine()) != null) {
                rows.add(parseLine(line));
            }
        }

        return rows;
    }

    private static String[] parseLine(String line) {

        List<String> values = new ArrayList<>();
        StringBuilder value = new StringBuilder();
        boolean insideQuotes = false;

        for (int i = 0; i < line.length(); i++) {

            char ch = line.charAt(i);

            if (ch == '"') {

                if (insideQuotes && i + 1 < line.length()
                        && line.charAt(i + 1) == '"') {

                    value.append('"');
                    i++;

                } else {
                    insideQuotes = !insideQuotes;
                }

            } else if (ch == ',' && !insideQuotes) {

                values.add(value.toString().trim());
                value.setLength(0);

            } else {
                value.append(ch);
            }
        }

        values.add(value.toString().trim());

        return values.toArray(new String[0]);
    }

    public static void writeCSV(File file, List<String[]> rows)
            throws IOException {

        try (BufferedWriter writer =
                     new BufferedWriter(new FileWriter(file))) {

            for (String[] row : rows) {

                for (int i = 0; i < row.length; i++) {

                    String value = row[i] == null ? "" : row[i];

                    value = value.replace("\"", "\"\"");

                    writer.write("\"" + value + "\"");

                    if (i < row.length - 1) {
                        writer.write(",");
                    }
                }

                writer.newLine();
            }
        }
    }
}
