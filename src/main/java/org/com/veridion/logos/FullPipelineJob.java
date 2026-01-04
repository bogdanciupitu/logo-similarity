package org.com.veridion.logos;

import lombok.extern.slf4j.Slf4j;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericRecord;
import org.apache.flink.api.common.RuntimeExecutionMode;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.RichFlatMapFunction;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.configuration.RestOptions;
import org.apache.flink.connector.file.src.FileSource;
import org.apache.flink.core.fs.Path;
import org.apache.flink.formats.parquet.avro.AvroParquetReaders;
import org.apache.flink.streaming.api.datastream.AsyncDataStream;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.util.CloseableIterator;
import org.apache.flink.util.Collector;
import org.com.veridion.logos.functions.AsyncLogoHashWrapper;
import org.com.veridion.logos.functions.AsyncLogoRefinementFunction;
import org.com.veridion.logos.model.HashedLogo;
import org.com.veridion.logos.model.PipelineLogo;
import org.com.veridion.logos.service.LogoClusteringService;

import java.net.CookieHandler;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Main entry point for the Logo Processing Pipeline using Apache Flink.
 */
@Slf4j
public class FullPipelineJob {

    // Configuration Constants
    private static final String INPUT_PARQUET_PATH = "input/logos.snappy.parquet";
    private static final String OUTPUT_DIRECTORY = "output/logo_clusters/";
    private static final int FLINK_PARALLELISM = 12;
    private static final int ASYNC_TIMEOUT_SECONDS = 250;
    private static final int ASYNC_CAPACITY = 1000;

    // Counter for RAW input records (before deduplication)
    public static final AtomicLong rawInputCounter = new AtomicLong(0);

    public static void main(String[] args) throws Exception {
        long startTime = System.currentTimeMillis();

        // GLOBAL CONFIGURATION: Silence logs and disable cookies
        configureGlobalEnvironment();

        log.info("Starting FULL Logo Pipeline");

        // 1. Setup Flink Environment
        Configuration flinkConfig = new Configuration();
        flinkConfig.set(RestOptions.PORT, 8081);

        StreamExecutionEnvironment env = StreamExecutionEnvironment.createLocalEnvironmentWithWebUI(flinkConfig);
        env.setRuntimeMode(RuntimeExecutionMode.STREAMING);
        env.setParallelism(FLINK_PARALLELISM);
        env.getCheckpointConfig().disableCheckpointing();

        // 2. Define Pipeline Source
        Schema parquetSchema = new Schema.Parser().parse("""
            {"type":"record","name":"LogoRecord","fields":[{"name":"domain","type":["null","string"],"default":null}]}
        """);

        FileSource<GenericRecord> parquetSource = FileSource.forRecordStreamFormat(
                AvroParquetReaders.forGenericRecord(parquetSchema),
                new Path(INPUT_PARQUET_PATH)
        ).build();

        // 3. Stage: Extract and Deduplicate Domains
        DataStream<PipelineLogo> uniqueDomainsStream = env
                .fromSource(parquetSource, WatermarkStrategy.noWatermarks(), "Parquet Source")
                .flatMap(new DeduplicationMapFunction())
                .name("Extract & Dedup Domains");

        // 4. Stage: Web Scraping
        DataStream<PipelineLogo> scrapedLogosStream = AsyncDataStream.unorderedWait(
                uniqueDomainsStream,
                new AsyncLogoRefinementFunction(),
                ASYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS,
                ASYNC_CAPACITY
        ).name("Async Logo Scraping");

        // 5. Stage: Hashing (Download & Compute)
        DataStream<HashedLogo> hashedLogosStream = AsyncDataStream.unorderedWait(
                scrapedLogosStream,
                new AsyncLogoHashWrapper(),
                ASYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS,
                ASYNC_CAPACITY
        ).name("Async Logo Hashing");

        // 6. Execute Pipeline & Collect Results
        log.info("Executing Flink Pipeline & Collecting Results...");
        List<HashedLogo> collectedLogos = new ArrayList<>();

        try (CloseableIterator<HashedLogo> iterator = hashedLogosStream.executeAndCollect()) {
            while (iterator.hasNext()) {
                collectedLogos.add(iterator.next());
            }
        } catch (Throwable e) {
            if (!e.toString().contains("MiniCluster") && !e.toString().contains("shut down")) {
                e.printStackTrace();
            }
        }

        // 7. Post-Processing: Statistics & Clustering
        long rawCount = rawInputCounter.get();
        LogoClusteringService clusteringService = new LogoClusteringService();

        clusteringService.processResults(collectedLogos, rawCount, OUTPUT_DIRECTORY);

        long totalDurationSec = (System.currentTimeMillis() - startTime) / 1000;
        log.info("FULL JOB COMPLETED successfully in {} seconds.", totalDurationSec);
    }

    private static void configureGlobalEnvironment() {
        try {
            CookieHandler.setDefault(null);
            Logger.getLogger("java.net.CookieManager").setLevel(Level.OFF);
            Logger.getLogger("org.apache.batik").setLevel(Level.OFF);
            Logger.getLogger("org.apache.flink.runtime.minicluster.MiniCluster").setLevel(Level.OFF);
        } catch (Exception ignored) {}
    }

    /**
     * Inner class for deduplicating domains.
     * Also counts the RAW input records.
     */
    public static class DeduplicationMapFunction extends RichFlatMapFunction<GenericRecord, PipelineLogo> {
        private final Set<String> seenDomains = ConcurrentHashMap.newKeySet();

        @Override
        public void flatMap(GenericRecord record, Collector<PipelineLogo> out) {
            rawInputCounter.incrementAndGet();

            Object domainObj = record.get("domain");
            if (domainObj != null) {
                String domain = domainObj.toString().trim();
                if (!domain.isBlank() && seenDomains.add(domain)) {
                    out.collect(new PipelineLogo(domain, null, "INITIAL"));
                }
            }
        }
    }
}