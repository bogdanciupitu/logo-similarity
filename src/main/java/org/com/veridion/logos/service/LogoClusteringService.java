package org.com.veridion.logos.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.com.veridion.logos.model.HashedLogo;
import org.com.veridion.logos.utils.LogoSimilarity;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;

/**
 * Service responsible for post-processing collected logos.
 * <p>
 * This class handles:
 * 1. Generating detailed statistical reports on the processed data.
 * 2. Clustering logos based on visual similarity (using perceptual hashes).
 * 3. Persisting the final results to JSON and CSV formats.
 */
@Slf4j
public class LogoClusteringService {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Main entry point for processing the collected logo data.
     *
     * @param allLogos      The list of all logos collected from the pipeline.
     * @param rawInputCount The total number of raw records read from the source (before deduplication).
     * @param outputDir     The directory where output files will be written.
     * @throws Exception If file writing operations fail.
     */
    public void processResults(List<HashedLogo> allLogos, long rawInputCount, String outputDir) throws Exception {
        printStatistics(allLogos, rawInputCount);
        runClusteringAndReporting(allLogos, outputDir);
    }

    /**
     * Generates and logs detailed statistics about the processed logos, including sources, formats, and error rates.
     */
    private void printStatistics(List<HashedLogo> logos, long rawInputCount) {
        long totalUniqueProcessed = logos.size();
        long webp = 0, jpg = 0, png = 0, svg = 0, ico = 0, unknown = 0;
        long googleSource = 0, directSource = 0;
        long errors = 0;

        for (HashedLogo hash : logos) {
            String url = hash.getLogoUrl();

            // Check for invalid hashes (indicating extraction failures)
            if (hash.getPHash() == -1) {
                errors++;
            }

            if (url == null) {
                unknown++;
                continue;
            }

            String lower = url.toLowerCase();

            // Classify by Source (Direct vs. Google Fallback)
            if (lower.contains("google.com/s2/favicons")) {
                googleSource++;
            } else {
                directSource++;
            }

            // Classify by File Format
            if (lower.contains(".svg") || lower.startsWith("data:image/svg")) {
                svg++;
            } else if (lower.contains(".png")) {
                png++;
            } else if (lower.contains(".jpg") || lower.contains(".jpeg")) {
                jpg++;
            } else if (lower.contains(".webp")) {
                webp++;
            } else if (lower.contains(".ico")) {
                ico++;
            } else {
                unknown++;
            }
        }

        log.info("""
                
                LOGO STATISTICS
                =================================================
                INPUT STATS:
                   • Raw Records (Parquet): {}
                   • Unique Domains:        {}
                
                SOURCES (Unique):
                   • Direct Extraction:     {}
                   • Google Favicon:        {}
                
                FORMATS (Unique):
                   • SVG:                   {}
                   • PNG:                   {}
                   • JPG:                   {}
                   • WEBP:                  {}
                   • ICO/Other:             {}
                
                STATUS:
                   • Valid Hash:            {}
                   • Errors (-1):           {}
                =================================================
                """,
                rawInputCount, totalUniqueProcessed,
                directSource, googleSource,
                svg, png, jpg, webp, (ico + unknown),
                (totalUniqueProcessed - errors), errors);
    }

    /**
     * Executes the clustering logic (visual only) and writes the results to disk.
     */
    private void runClusteringAndReporting(List<HashedLogo> allLogos, String outputDir) throws Exception {
        if (allLogos.isEmpty()) {
            return;
        }

        List<HashedLogo> validLogos = new ArrayList<>();
        List<HashedLogo> errorLogos = new ArrayList<>();
        int garbageCount = 0;

        // 1. Filter valid logos based on entropy and hash validity
        for (HashedLogo hash : allLogos) {
            long p = hash.getPHash();
            if (p == -1) {
                errorLogos.add(hash);
            } else if (p != 0) {
                // Check entropy (complexity) of the hash to avoid blank or solid color images
                // A very low bit count usually indicates a featureless image
                if (Long.bitCount(p) >= 8 && Long.bitCount(p) <= 56) {
                    validLogos.add(hash);
                } else {
                    garbageCount++;
                }
            }
        }

        log.info("Clustering Prep: Valid={} | Errors(-1)={} | Garbage(Entropy<8)={}",
                validLogos.size(), errorLogos.size(), garbageCount);

        // 2. Visual Clustering
        // Group logos that look nearly identical based on perceptual hashing
        List<List<HashedLogo>> finalClusters = clusterBySimilarity(validLogos);
        log.info("Phase 1 (Visual Strict) clusters: {}", finalClusters.size());

        // Sorting by size
        finalClusters.sort((a, b) -> Integer.compare(b.size(), a.size()));

        // 3. Append Error Cluster
        if (!errorLogos.isEmpty()) {
            finalClusters.add(errorLogos);
            log.info("Added ERROR cluster with {} items.", errorLogos.size());
        }

        // 4. Write Outputs
        Files.createDirectories(Paths.get(outputDir));
        writeJson(finalClusters, outputDir);
        writeCsv(finalClusters, outputDir);
    }

    private List<List<HashedLogo>> clusterBySimilarity(List<HashedLogo> logos) {
        int n = logos.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }

        for (int i = 0; i < n; i++) {
            HashedLogo a = logos.get(i);
            for (int j = i + 1; j < n; j++) {
                HashedLogo b = logos.get(j);
                // Union if visually similar
                if (LogoSimilarity.isSimilar(a, b)) {
                    union(parent, i, j);
                }
            }
        }

        return buildClusters(logos, parent);
    }

    private List<List<HashedLogo>> buildClusters(List<HashedLogo> items, int[] parent) {
        Map<Integer, List<HashedLogo>> groups = new LinkedHashMap<>();
        for (int i = 0; i < items.size(); i++) {
            groups.computeIfAbsent(find(parent, i), k -> new ArrayList<>()).add(items.get(i));
        }
        return new ArrayList<>(groups.values());
    }

    private int find(int[] parent, int x) {
        if (parent[x] != x) {
            parent[x] = find(parent, parent[x]);
        }
        return parent[x];
    }

    private void union(int[] parent, int a, int b) {
        int ra = find(parent, a);
        int rb = find(parent, b);
        if (ra != rb) {
            parent[rb] = ra;
        }
    }

    private void writeJson(List<List<HashedLogo>> clusters, String outputDir) throws Exception {
        List<Map<String, Object>> json = new ArrayList<>();
        int id = 0;
        for (List<HashedLogo> cluster : clusters) {
            Map<String, Object> obj = new LinkedHashMap<>();
            obj.put("id", id++);
            obj.put("size", cluster.size());
            List<Map<String, Object>> items = new ArrayList<>();
            for (HashedLogo hash : cluster) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("domain", hash.getDomain());
                item.put("phash", hash.getPHash());
                items.add(item);
            }
            obj.put("items", items);
            json.add(obj);
        }
        Files.writeString(Paths.get(outputDir + "clusters.json"), MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(json));
        log.info("JSON written to: {}clusters.json", outputDir);
    }

    private void writeCsv(List<List<HashedLogo>> clusters, String outputDir) throws Exception {
        StringBuilder csv = new StringBuilder();
        csv.append("cluster_id,cluster_size,domain,phash,dhash\n");
        int id = 0;
        for (List<HashedLogo> cluster : clusters) {
            int size = cluster.size();
            for (HashedLogo hash : cluster) {
                csv.append(id).append(",")
                        .append(size).append(",")
                        .append(hash.getDomain()).append(",")
                        .append(hash.getPHash()).append(",")
                        .append(hash.getDHash()).append("\n");
            }
            id++;
        }
        Files.writeString(Paths.get(outputDir + "clusters.csv"), csv.toString());
        log.info("CSV written to: {}clusters.csv", outputDir);
    }
}