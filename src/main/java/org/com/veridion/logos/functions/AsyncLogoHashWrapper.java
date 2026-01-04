package org.com.veridion.logos.functions;

import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.streaming.api.functions.async.ResultFuture;
import org.apache.flink.streaming.api.functions.async.RichAsyncFunction;
import org.com.veridion.logos.model.HashedLogo;
import org.com.veridion.logos.model.Hashes;
import org.com.veridion.logos.model.PipelineLogo;
import org.com.veridion.logos.utils.LogoHashExtractor;

import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.util.Collections;
import java.util.concurrent.*;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Flink Async Operator responsible for computing perceptual image hashes (pHash, dHash, etc.).
 * <p>
 * This operator performs I/O-intensive tasks (downloading images and rendering SVGs)
 * using a dedicated thread pool to avoid blocking the main Flink data processing thread.
 * It includes built-in retry mechanisms and fallback logic for failed downloads.
 */
@Slf4j
public class AsyncLogoHashWrapper extends RichAsyncFunction<PipelineLogo, HashedLogo> {

    // Configuration Constants
    private static final int THREAD_POOL_SIZE = 8;
    private static final long ASYNC_TIMEOUT_SECONDS = 250;
    private static final int MAX_RETRY_ATTEMPTS = 2;
    private static final long RETRY_DELAY_MS = 500;

    /**
     * Dedicated executor service for I/O operations.
     * Marked as 'transient' because it is not serializable by Flink; it is initialized at runtime.
     */
    private transient ExecutorService executorService;

    @Override
    public void open(OpenContext context) {
        // Ensure every parallel instance disables cookies to stop SEVERE logs from worker threads
        try {
            CookieHandler.setDefault(new CookieManager(null, CookiePolicy.ACCEPT_NONE));
            Logger.getLogger("java.net.CookieManager").setLevel(Level.OFF);
        } catch (Exception ignored) {}

        // Initialize the fixed thread pool to limit concurrent downloads per TaskManager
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
    public void asyncInvoke(PipelineLogo inputLogo, ResultFuture<HashedLogo> resultFuture) {
        CompletableFuture
                .supplyAsync(() -> computeHashWithRetry(inputLogo), this.executorService)
                .orTimeout(ASYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .exceptionally(exception -> {
                    // Log errors that escape the internal retry mechanism (e.g., TimeoutException)
                    log.error("[ASYNC FAIL] Processing failed for domain: {} - Error: {}",
                            inputLogo.domain, exception.getMessage());
                    return createFallbackLogo(inputLogo);
                })
                .thenAccept(hashedLogo -> {
                    // Emit the result (either valid or fallback) downstream
                    resultFuture.complete(Collections.singleton(hashedLogo));
                });
    }

    @Override
    public void timeout(PipelineLogo inputLogo, ResultFuture<HashedLogo> resultFuture) {
        // Triggered by Flink if the CompletableFuture does not complete within the timeout
        log.warn("[TIMEOUT] Flink Async Timeout triggered for domain: {}", inputLogo.domain);
        resultFuture.complete(Collections.singleton(createFallbackLogo(inputLogo)));
    }

    /**
     * Attempts to compute image hashes with a retry mechanism.
     *
     * @param logo The input PipelineLogo containing the image URL.
     * @return A valid HashedLogo object or a fallback object if all attempts fail.
     */
    private HashedLogo computeHashWithRetry(PipelineLogo logo) {
        // Fast-fail if the URL is missing or empty
        if (logo.logoUrl == null || logo.logoUrl.trim().isEmpty()) {
            return createFallbackLogo(logo);
        }

        for (int attempt = 1; attempt <= MAX_RETRY_ATTEMPTS; attempt++) {
            try {
                // Call the static extractor logic
                Hashes computedHashes = LogoHashExtractor.hash(logo.logoUrl);

                // If a valid result is returned, map it and return immediately
                if (computedHashes != null) {
                    return new HashedLogo(
                            logo.domain,
                            logo.logoUrl,
                            computedHashes.p,
                            computedHashes.d,
                            computedHashes.a,
                            computedHashes.m,
                            computedHashes.c
                    );
                }
            } catch (Exception e) {
                // Wait briefly before retrying, but only if attempts remain
                if (attempt < MAX_RETRY_ATTEMPTS) {
                    try {
                        Thread.sleep(RETRY_DELAY_MS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt(); // Restore interrupted status
                    }
                }
            }
        }

        // If execution reaches here, all retry attempts have failed
        return createFallbackLogo(logo);
    }

    /**
     * Creates an empty HashedLogo object (all hash values set to -1).
     * This acts as a "dead letter" to ensure the pipeline continues processing other records.
     */
    private HashedLogo createFallbackLogo(PipelineLogo logo) {
        return new HashedLogo(
                logo.domain,
                logo.logoUrl,
                -1L, -1L, -1L, -1L, -1L
        );
    }
}