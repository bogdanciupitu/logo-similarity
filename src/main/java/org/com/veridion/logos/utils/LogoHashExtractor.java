package org.com.veridion.logos.utils;

import dev.brachtendorf.jimagehash.hash.Hash;
import dev.brachtendorf.jimagehash.hashAlgorithms.*;
import org.apache.batik.transcoder.ErrorHandler;
import org.apache.batik.transcoder.TranscoderException;
import org.apache.batik.transcoder.TranscoderInput;
import org.apache.batik.transcoder.TranscoderOutput;
import org.apache.batik.transcoder.image.PNGTranscoder;
import org.com.veridion.logos.model.Hashes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import javax.net.ssl.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.CookieHandler;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.Map;
import java.util.logging.Level;

/**
 * Utility class responsible for downloading images and computing their visual hashes.
 * <p>
 * Features:
 * <ul>
 * <li>Robust downloading with retries and browser emulation.</li>
 * <li>SVG to PNG conversion using Apache Batik.</li>
 * <li>Safe handling of corrupt SVGs (e.g. stroke="null").</li>
 * <li>Computation of 5 different perceptual hashes.</li>
 * </ul>
 */
public final class LogoHashExtractor {

    private static final Logger LOG = LoggerFactory.getLogger(LogoHashExtractor.class);

    // Configuration Constants
    private static final int NORMALIZED_SIZE = 64;
    private static final int CONNECTION_TIMEOUT_MS = 6000;
    private static final int MAX_DOWNLOAD_ATTEMPTS = 3;
    private static final long GOOGLE_FAVICON_HASH = -6481072829799095908L;

    // Hashing Algorithms
    private static final PerceptiveHash PHASH_ALGO = new PerceptiveHash(NORMALIZED_SIZE);
    private static final DifferenceHash DHASH_ALGO = new DifferenceHash(NORMALIZED_SIZE, DifferenceHash.Precision.Simple);
    private static final AverageHash AHASH_ALGO = new AverageHash(NORMALIZED_SIZE);
    private static final MedianHash MHASH_ALGO = new MedianHash(NORMALIZED_SIZE);
    private static final AverageColorHash CHASH_ALGO = new AverageColorHash(4);

    private static final Map<String, String> BROWSER_HEADERS = Map.of(
            "User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
            "Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8",
            "Accept-Language", "en-US,en;q=0.9",
            "Connection", "keep-alive"
    );

    static {
        // 1. Disable cookies globally to prevent "SEVERE: Invalid cookie" logs.
        // Using null is the most effective way to stop Java from parsing bad cookies.
        try {
            CookieHandler.setDefault(null);
            java.util.logging.Logger.getLogger("java.net.CookieManager").setLevel(Level.OFF);
        } catch (Exception ignored) {}

        // 2. Silence Apache Batik internal logging.
        java.util.logging.Logger.getLogger("org.apache.batik").setLevel(Level.OFF);

        ImageIO.scanForPlugins();
        trustAllCertificates();
    }

    private LogoHashExtractor() {
        // Private constructor to prevent instantiation
    }

    /**
     * Downloads an image from the specified URL and computes its perceptual hashes.
     *
     * @param logoUrl The URL of the image to process.
     * @return A {@link Hashes} object containing the computed values, or a fallback object on failure.
     */
    public static Hashes hash(String logoUrl) {
        if (LOG.isDebugEnabled()) LOG.debug("[HASH START] Processing: {}", logoUrl);

        try {
            if (logoUrl == null || logoUrl.isBlank()) {
                return weakFallback("null");
            }

            // 1. Attempt direct download
            byte[] imageBytes = downloadBytesWithRetry(logoUrl, true, 0);

            // 2. If direct download fails, try Google Favicon fallback
            if (imageBytes == null || imageBytes.length == 0) {
                return tryGoogleFaviconFallback(logoUrl);
            }

            // 3. Decode image bytes
            BufferedImage img = decodeImage(imageBytes, logoUrl);
            if (img == null) {
                return tryGoogleFaviconFallback(logoUrl);
            }

            // 4. Normalize and Hash
            BufferedImage normalized = normalizeImage(img);
            Hashes h = strongHash(normalized);

            if (LOG.isDebugEnabled()) {
                LOG.debug("[HASH SUCCESS] {} -> pHash: {}", logoUrl, h.p);
            }

            return h;

        } catch (Throwable e) {
            LOG.error("[HASH ERROR] Critical error for {}: {}", logoUrl, e.getMessage());
            return weakFallback(logoUrl);
        }
    }

    private static Hashes tryGoogleFaviconFallback(String originalUrl) {
        try {
            String domain = extractCleanDomain(originalUrl);
            String faviconUrl = "https://www.google.com/s2/favicons?domain=" + domain + "&sz=128";

            if (LOG.isDebugEnabled()) {
                LOG.debug("[FALLBACK] Trying Google Favicon: {}", faviconUrl);
            }

            byte[] bytes = downloadBytesWithRetry(faviconUrl, false, 0);
            if (bytes == null || bytes.length == 0) {
                return weakFallback(originalUrl);
            }

            BufferedImage img = decodeImage(bytes, "google-fallback-" + domain);
            if (img == null) {
                return weakFallback(originalUrl);
            }

            BufferedImage normalized = normalizeImage(img);
            Hashes h = strongHash(normalized);

            // Filter out the default Google "globe" icon (indicates no favicon found)
            if (h.p == GOOGLE_FAVICON_HASH) {
                return weakFallback(originalUrl);
            }

            return h;
        } catch (Throwable e) {
            return weakFallback(originalUrl);
        }
    }

    private static byte[] downloadBytesWithRetry(String urlStr, boolean useReferer, int attempt) {
        try {
            if (attempt >= MAX_DOWNLOAD_ATTEMPTS) {
                return null;
            }

            URL url = new URL(urlStr);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            BROWSER_HEADERS.forEach(conn::setRequestProperty);

            if (useReferer) {
                conn.setRequestProperty("Referer", url.getProtocol() + "://" + url.getHost() + "/");
            }

            conn.setConnectTimeout(CONNECTION_TIMEOUT_MS);
            conn.setReadTimeout(CONNECTION_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setUseCaches(false); // Disable caching to ensure cookie handler fix works

            int status = conn.getResponseCode();

            // Handle Rate Limiting (429)
            if (status == 429) {
                Thread.sleep(1000L * (attempt + 1));
                return downloadBytesWithRetry(urlStr, useReferer, attempt + 1);
            }

            // Handle Redirects
            if (status >= 300 && status < 400) {
                String location = conn.getHeaderField("Location");
                if (location != null) {
                    return downloadBytesWithRetry(location, useReferer, attempt);
                }
            }

            if (status >= 400) {
                return null;
            }

            try (InputStream in = conn.getInputStream()) {
                return in.readAllBytes();
            }
        } catch (Throwable e) {
            return null;
        }
    }

    private static BufferedImage decodeImage(byte[] data, String urlForLog) {
        try {
            if (isSvgContent(data)) {
                return renderSvgToImage(data, urlForLog);
            }

            try (ByteArrayInputStream bis = new ByteArrayInputStream(data)) {
                return ImageIO.read(bis);
            }
        } catch (Throwable e) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("[DECODE] Failed to decode image from {}: {}", urlForLog, e.toString());
            }
            return null;
        }
    }

    private static boolean isSvgContent(byte[] data) {
        if (data.length < 10) {
            return false;
        }

        String h = new String(data, 0, Math.min(data.length, 200)).toLowerCase();
        return h.contains("<svg") || h.contains("<?xml");
    }

    private static BufferedImage renderSvgToImage(byte[] svgBytes, String urlForLog) {
        try {
            // PRE-VALIDATION: Check for known corrupt SVG patterns (e.g. stroke="null")
            String svgContent = new String(svgBytes, StandardCharsets.UTF_8);
            if (svgContent.contains("stroke=\"null\"") || svgContent.contains("stroke='null'")) {
                LOG.warn("[SVG SKIP] Detected corrupt 'stroke=null' in {}. Skipping Batik.", urlForLog);
                return null;
            }

            PNGTranscoder t = new PNGTranscoder();

            // Silent Error Handler to stop Batik from printing to System.err
            t.setErrorHandler(new ErrorHandler() {
                @Override public void error(TranscoderException ex) {}
                @Override public void fatalError(TranscoderException ex) throws TranscoderException { throw ex; }
                @Override public void warning(TranscoderException ex) {}
            });

            t.addTranscodingHint(PNGTranscoder.KEY_WIDTH, 256f);
            t.addTranscodingHint(PNGTranscoder.KEY_HEIGHT, 256f);

            try (ByteArrayInputStream is = new ByteArrayInputStream(svgBytes);
                 ByteArrayOutputStream os = new ByteArrayOutputStream()) {

                t.transcode(new TranscoderInput(is), new TranscoderOutput(os));

                try (ByteArrayInputStream png = new ByteArrayInputStream(os.toByteArray())) {
                    return ImageIO.read(png);
                }
            }
        } catch (Throwable e) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("[SVG ERROR] Batik failed for {}: {}", urlForLog, e.getMessage());
            }
            return null;
        }
    }

    private static BufferedImage normalizeImage(BufferedImage raw) {
        BufferedImage out = new BufferedImage(NORMALIZED_SIZE, NORMALIZED_SIZE, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();

        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);

        // Fill background with light gray to handle transparency
        g.setColor(Color.LIGHT_GRAY);
        g.fillRect(0, 0, NORMALIZED_SIZE, NORMALIZED_SIZE);

        // Calculate aspect-ratio safe dimensions
        double scale = Math.min((double) NORMALIZED_SIZE / raw.getWidth(), (double) NORMALIZED_SIZE / raw.getHeight());
        int w = Math.max(1, (int) (raw.getWidth() * scale));
        int h = Math.max(1, (int) (raw.getHeight() * scale));

        int x = (NORMALIZED_SIZE - w) / 2;
        int y = (NORMALIZED_SIZE - h) / 2;

        g.drawImage(raw, x, y, w, h, null);
        g.dispose();

        return out;
    }

    private static Hashes strongHash(BufferedImage img) {
        return new Hashes(
                toLong(PHASH_ALGO.hash(img)),
                toLong(DHASH_ALGO.hash(img)),
                toLong(AHASH_ALGO.hash(img)),
                toLong(MHASH_ALGO.hash(img)),
                toLong(CHASH_ALGO.hash(img))
        );
    }

    private static Hashes weakFallback(String seed) {
        return new Hashes(-1, -1, -1, -1, -1);
    }

    private static long toLong(Hash h) {
        return h.getHashValue().longValue();
    }

    private static String extractCleanDomain(String urlStr) {
        try {
            if (!urlStr.startsWith("http")) {
                urlStr = "https://" + urlStr;
            }

            String host = new URL(urlStr).getHost();
            return host.startsWith("www.") ? host.substring(4) : host;
        } catch (Exception e) {
            return "google.com";
        }
    }

    private static void trustAllCertificates() {
        try {
            TrustManager[] trustAllCerts = new TrustManager[]{new X509TrustManager() {
                public X509Certificate[] getAcceptedIssuers() { return null; }
                public void checkClientTrusted(X509Certificate[] c, String a) {}
                public void checkServerTrusted(X509Certificate[] c, String a) {}
            }};
            SSLContext sc = SSLContext.getInstance("SSL");
            sc.init(null, trustAllCerts, new java.security.SecureRandom());
            HttpsURLConnection.setDefaultSSLSocketFactory(sc.getSocketFactory());
            HttpsURLConnection.setDefaultHostnameVerifier((h, s) -> true);
        } catch (Exception ignored) {}
    }
}