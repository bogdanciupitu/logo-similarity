package org.com.veridion.logos.functions;

import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.streaming.api.functions.async.ResultFuture;
import org.apache.flink.streaming.api.functions.async.RichAsyncFunction;
import org.com.veridion.logos.model.PipelineLogo;
import org.com.veridion.logos.utils.LogoExtractor;

import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Flink Async Operator responsible for refining logo URLs via web scraping.
 * <p>
 * This operator takes a domain (and potentially an initial logo URL) and attempts
 * to find a higher-quality or more accurate logo by scanning the target website's
 * HTML, metadata, and JSON-LD tags using {@link LogoExtractor}.
 * <p>
 * It uses a larger thread pool compared to the hashing operator because web scraping
 * is primarily a network-bound operation (waiting for HTML responses), allowing for
 * higher concurrency.
 */
@Slf4j
public class AsyncLogoRefinementFunction extends RichAsyncFunction<PipelineLogo, PipelineLogo> {

    // Configuration Constants
    private static final int THREAD_POOL_SIZE = 24;
    private static final String SOURCE_TYPE_SMART = "HTML_SMART";

    /**
     * Dedicated executor service for web scraping tasks.
     * Marked as 'transient' because it is not serializable by Flink; it is initialized at runtime.
     */
    private transient ExecutorService executorService;

    @Override
    public void open(OpenContext context) {
        // Initialize the fixed thread pool for parallel scraping.
        // We use a larger pool (24 threads) to maximize throughput for network-bound tasks.
        this.executorService = Executors.newFixedThreadPool(THREAD_POOL_SIZE);
    }

    @Override
    public void close() {
        // Gracefully shut down the executor service to prevent resource leaks
        if (this.executorService != null) {
            this.executorService.shutdownNow();
        }
    }

    @Override
    public void asyncInvoke(PipelineLogo inputLogo, ResultFuture<PipelineLogo> resultFuture) {
        CompletableFuture.supplyAsync(() -> {
            try {
                // Attempt to extract the best logo URL from the domain
                String bestLogoUrl = LogoExtractor.extractBest(inputLogo.domain);

                // If extraction was successful and returned a valid URL
                if (bestLogoUrl != null) {
                    // Create a new PipelineLogo with the refined URL and updated source
                    return new PipelineLogo(inputLogo.domain, bestLogoUrl, SOURCE_TYPE_SMART);
                } else {
                    // If extraction failed to find anything better, keep the original
                    return inputLogo;
                }
            } catch (Exception e) {
                // In case of any error (network, parsing), fallback to the original input
                return inputLogo;
            }
        }, this.executorService).thenAccept(result -> {
            // Emit the result (either the refined logo or the original one) downstream
            resultFuture.complete(Collections.singleton(result));
        });
    }

    @Override
    public void timeout(PipelineLogo inputLogo, ResultFuture<PipelineLogo> resultFuture) {
        // If the scraping takes too long, we simply pass the original logo downstream
        // to ensure the pipeline keeps moving without data loss.
        resultFuture.complete(Collections.singleton(inputLogo));
    }
}