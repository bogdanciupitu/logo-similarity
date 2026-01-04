package org.com.veridion.logos.utils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import javax.net.ssl.*;
import java.net.URL;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Utility class for extracting high-quality logo URLs from web pages.
 * <p>
 * This extractor employs a heuristic strategy involving:
 * <ul>
 * <li>Parsing JSON-LD structured data for Organization logos.</li>
 * <li>Scanning the DOM for images with relevant attributes (e.g., class="logo").</li>
 * <li>Checking meta tags like OpenGraph and Twitter cards.</li>
 * </ul>
 * It scores candidates based on their likelihood of being the main logo and returns the best match.
 */
public final class LogoExtractor {

    // Headers to mimic a real browser request
    private static final Map<String, String> BROWSER_HEADERS = Map.ofEntries(
            Map.entry("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"),
            Map.entry("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8"),
            Map.entry("Accept-Language", "en-US,en;q=0.9"),
            Map.entry("Connection", "keep-alive"),
            Map.entry("Upgrade-Insecure-Requests", "1"),
            Map.entry("Sec-Fetch-Dest", "document"),
            Map.entry("Sec-Fetch-Mode", "navigate"),
            Map.entry("Sec-Fetch-Site", "none"),
            Map.entry("Sec-Fetch-User", "?1")
    );

    private static final ObjectMapper JSON = new ObjectMapper();

    // Regex patterns for scoring logic
    private static final Pattern NEGATIVE_KEYWORDS = Pattern.compile(
            "partner|sponsor|member|donor|award|cert|social|facebook|twitter|instagram|linkedin|youtube|pinterest|search|cart|user|arrow|blank|pixel|loading|sprite|rating|star|visa|mastercard|paypal|amex|stripe|marketing|web-design|agency|powered-by|created-by|payment|icon",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern POSITIVE_KEYWORDS = Pattern.compile(
            "logo|brand|header|navbar|custom-logo|site-logo|nav-brand|img-logo",
            Pattern.CASE_INSENSITIVE
    );

    static {
        // Initialize SSL context to trust all certificates for scraping purposes
        trustAllCertificates();
    }

    private LogoExtractor() {
        // Private constructor to prevent instantiation of utility class
    }

    /**
     * Attempts to find the best logo URL for the given domain.
     *
     * @param domain The target domain (e.g., "veridion.com").
     * @return The URL of the best logo found, or a fallback URL (Google Favicon) if extraction fails.
     */
    public static String extractBest(String domain) {
        String base = normalize(domain);
        String cleanDomain = getCleanDomain(base);

        try {
            Connection connection = Jsoup.connect(base)
                    .headers(BROWSER_HEADERS)
                    .timeout(20000)
                    .followRedirects(true)
                    .ignoreHttpErrors(true);

            Connection.Response response = connection.execute();

            // Check if the request was blocked by a WAF or Captcha
            if (isBlocked(response)) {
                return getGoogleFallback(cleanDomain);
            }

            Document doc = response.parse();
            if (doc.baseUri().isEmpty()) {
                doc.setBaseUri(response.url().toString());
            }
            cleanDomain = getCleanDomain(doc.baseUri());

            Map<String, Integer> candidates = new HashMap<>();

            // Priority 1: Check Structured Data (JSON-LD)
            scanJsonLdRecursive(doc, candidates);

            // Priority 2: Scan HTML DOM images
            scanDomImages(doc, candidates, cleanDomain, doc.baseUri());

            // Priority 3: Check Meta Tags
            scanMetaTags(doc, candidates);

            // Select the candidate with the highest score
            return candidates.entrySet().stream()
                    .filter(e -> e.getValue() > 0)
                    .sorted((a, b) -> b.getValue().compareTo(a.getValue()))
                    .map(Map.Entry::getKey)
                    .findFirst()
                    .orElse(getGoogleFallback(cleanDomain));

        } catch (Exception e) {
            return getGoogleFallback(cleanDomain);
        }
    }

    /**
     * Checks if the response body indicates blocking by security services.
     */
    private static boolean isBlocked(Connection.Response response) {
        int status = response.statusCode();
        if (status >= 400) {
            return true;
        }

        String body = response.body();
        return body.contains("Just a moment...") ||
                body.contains("challenge-platform") ||
                body.contains("sgcaptcha") ||
                body.contains("Attention Required!");
    }

    /**
     * Scans all <img> and <svg> elements in the DOM and scores them based on attributes.
     */
    private static void scanDomImages(Document doc, Map<String, Integer> candidates, String fullDomain, String baseUrl) {
        Elements elements = doc.select("img, svg, picture source, input[type=image], [itemprop=logo]");
        String simpleName = fullDomain.contains(".") ? fullDomain.split("\\.")[0] : fullDomain;

        for (Element el : elements) {
            String url = resolveBestSrc(doc, el);
            if (url == null) {
                continue;
            }

            url = cleanUrl(url);
            if (!isValidImageUrl(url, baseUrl)) {
                continue;
            }

            String cleanUrl = url.split("\\?")[0].toLowerCase();
            // Filter out tiny data URIs unless they are SVGs
            if (cleanUrl.startsWith("data:image") && (!cleanUrl.contains("svg+xml") || cleanUrl.length() < 300)) {
                continue;
            }
            if (!isValidExtension(cleanUrl)) {
                continue;
            }

            int score = 0;
            String lowerUrl = url.toLowerCase();
            String className = el.className().toLowerCase();
            String idName = el.id().toLowerCase();
            String altText = el.attr("alt").trim().toLowerCase();
            String title = el.attr("title").trim().toLowerCase();

            if (altText.isEmpty()) {
                altText = el.attr("aria-label").trim().toLowerCase();
            }

            // Analyze parent element (e.g., link to home)
            Element parent = el.parent();
            boolean isHomeLink = false;

            if (parent != null && parent.tagName().equals("a")) {
                String rawHref = parent.attr("href");

                if (rawHref != null && !isImageFile(rawHref) &&
                        (rawHref.equals("/") || rawHref.equals(baseUrl) || rawHref.contains(fullDomain))) {
                    score += 150;
                    isHomeLink = true;
                }
                if (parent.className().matches(".*(?i)(brand|logo|home|custom-logo).*")) {
                    score += 80;
                    isHomeLink = true;
                }
            }

            // Keyword scoring
            if (lowerUrl.contains("logo")) {
                score += 60;
            }
            if (lowerUrl.contains(simpleName)) {
                score += 40;
            }

            if (altText.contains("logo") || title.contains("logo")) {
                score += 40;
            }
            if (altText.contains(simpleName) || title.contains(simpleName)) {
                score += 40;
                if (isHomeLink) {
                    score += 50;
                }
            }
            if (isHomeLink && (altText.equals("home") || altText.equals("homepage"))) {
                score += 100;
            }

            // Attribute scoring
            if (el.hasAttr("itemprop") && el.attr("itemprop").equalsIgnoreCase("logo")) {
                score += 300;
            }
            if (POSITIVE_KEYWORDS.matcher(className).find() || POSITIVE_KEYWORDS.matcher(idName).find()) {
                score += 80;
            }

            // Negative/Positive modifiers
            if (lowerUrl.contains("white") || className.contains("white") || lowerUrl.contains("blanc") ||
                    className.contains("blanc") || lowerUrl.contains("light") || className.contains("light") ||
                    lowerUrl.contains("reverse") || lowerUrl.contains("-rev") || lowerUrl.contains("transp") ||
                    lowerUrl.contains("overlay")) {
                score -= 150;
            }

            if (lowerUrl.contains("color") || lowerUrl.contains("black") || lowerUrl.contains("dark") ||
                    className.contains("default") || lowerUrl.contains("standard") || lowerUrl.contains("main")) {
                score += 80;
            }

            if (lowerUrl.contains("svg") || lowerUrl.startsWith("data:image/svg")) {
                score += 30;
            }

            // Dimension filtering
            int width = parseDimension(el.attr("width"));
            int height = parseDimension(el.attr("height"));
            if (width == 0) {
                width = parseStyleDimension(el.attr("style"), "width");
            }
            if (height == 0) {
                height = parseStyleDimension(el.attr("style"), "height");
            }

            boolean isSvg = lowerUrl.contains("svg") || lowerUrl.startsWith("data:image/svg");

            if (!isSvg && !hasLogoInName(lowerUrl, altText, title, className, idName) && !isHomeLink) {
                if (width > 0 && width < 20 && height > 0 && height < 20) {
                    score -= 500;
                }
                if (width > 450 || height > 250) {
                    score -= 150;
                }
            }

            // Position scoring
            if (isInHeader(el)) {
                score += 60;
            }

            boolean isFooter = el.parents().stream().anyMatch(p -> p.tagName().equals("footer") || p.className().contains("footer"));
            if (isFooter) {
                if (hasLogoInName(lowerUrl, altText, title, className, idName)) {
                    score += 20;
                } else {
                    score -= 50;
                }
            }

            String context = className + " " + idName + " " + altText + " " + lowerUrl;
            if (NEGATIVE_KEYWORDS.matcher(context).find()) {
                score -= 300;
            }

            updateScore(candidates, url, score);
        }
    }

    private static boolean hasLogoInName(String url, String alt, String title, String cls, String id) {
        return url.contains("logo") || alt.contains("logo") || title.contains("logo") || cls.contains("logo") || id.contains("logo");
    }

    private static void scanJsonLdRecursive(Document doc, Map<String, Integer> candidates) {
        for (Element script : doc.select("script[type='application/ld+json']")) {
            try {
                JsonNode root = JSON.readTree(script.data());
                findLogoInJson(root, doc, candidates);
            } catch (Exception ignored) {}
        }
    }

    private static void findLogoInJson(JsonNode node, Document doc, Map<String, Integer> candidates) {
        if (node.isArray()) {
            node.forEach(item -> findLogoInJson(item, doc, candidates));
        } else if (node.isObject()) {
            if (node.has("logo")) {
                extractUrlFromObj(node.get("logo"), doc, candidates, 300);
            }

            if (node.has("@type") && isOrg(node.get("@type").asText())) {
                if (node.has("image")) {
                    extractUrlFromObj(node.get("image"), doc, candidates, 250);
                }
                if (node.has("url")) {
                    String u = node.get("url").asText();
                    if (isImageFile(u)) {
                        processAndAdd(u, doc, candidates, 200);
                    }
                }
            }

            node.fields().forEachRemaining(entry -> findLogoInJson(entry.getValue(), doc, candidates));
        }
    }

    private static void extractUrlFromObj(JsonNode node, Document doc, Map<String, Integer> candidates, int score) {
        String rawUrl = null;
        if (node.isTextual()) {
            rawUrl = node.asText();
        } else if (node.has("url")) {
            rawUrl = node.get("url").asText();
        } else if (node.has("contentUrl")) {
            rawUrl = node.get("contentUrl").asText();
        }

        if (rawUrl != null && !rawUrl.isBlank()) {
            processAndAdd(rawUrl, doc, candidates, score);
        }
    }

    private static void processAndAdd(String rawUrl, Document doc, Map<String, Integer> candidates, int score) {
        String clean = cleanUrl(rawUrl);
        if (clean == null) {
            return;
        }

        String absUrl = toAbs(doc, clean);
        if (isValidImageUrl(absUrl, doc.baseUri())) {
            updateScore(candidates, absUrl, score);
        }
    }

    private static boolean isValidImageUrl(String url, String baseUri) {
        if (url == null || url.isBlank()) {
            return false;
        }
        if (url.contains("#")) {
            return extracted();
        }

        String u = url.endsWith("/") ? url.substring(0, url.length()-1) : url;
        String b = baseUri.endsWith("/") ? baseUri.substring(0, baseUri.length()-1) : baseUri;

        return !u.equals(b);
    }

    private static boolean extracted() {
        return false;
    }

    private static String cleanUrl(String url) {
        if (url == null) {
            return null;
        }
        return url.replaceAll("[\\p{Cntrl}\\s]+", "").trim();
    }

    private static String toAbs(Document doc, String rel) {
        if (rel == null || rel.isBlank()) {
            return null;
        }
        rel = rel.trim();

        if (rel.startsWith("#")) {
            return null;
        }

        try {
            if (rel.startsWith("http") || rel.startsWith("data:")) {
                return rel;
            }
            if (rel.startsWith("//")) {
                return "https:" + rel;
            }

            if (rel.startsWith("/")) {
                URL base = new URL(doc.baseUri());
                return new URL(base.getProtocol(), base.getHost(), rel).toString();
            }

            return new URL(new URL(doc.baseUri()), rel).toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static String resolveBestSrc(Document doc, Element el) {
        String[] attrs = {"data-src", "data-original", "data-lazy-src", "data-retina"};
        for (String attr : attrs) {
            if (el.hasAttr(attr)) {
                return toAbs(doc, el.attr(attr));
            }
        }

        String srcset = el.attr("srcset");
        if (srcset == null || srcset.isBlank()) {
            srcset = el.attr("data-srcset");
        }

        if (srcset != null && !srcset.isBlank()) {
            return toAbs(doc, srcset.split(",")[0].trim().split("\\s+")[0]);
        }

        String src = el.attr("src");
        if (src != null) {
            if (src.startsWith("data:image/svg+xml")) {
                return src;
            }
            if (src.startsWith("data:")) {
                return null;
            }
        }

        return toAbs(doc, src);
    }

    private static String getGoogleFallback(String domain) {
        return "https://www.google.com/s2/favicons?domain=" + domain + "&sz=128";
    }

    private static String getCleanDomain(String urlStr) {
        try {
            if (!urlStr.startsWith("http")) {
                urlStr = "https://" + urlStr;
            }
            URL url = new URL(urlStr);
            String host = url.getHost();

            if (host.startsWith("www.")) {
                return host.substring(4);
            }

            return host;
        } catch (Exception e) {
            return "google.com";
        }
    }

    private static void updateScore(Map<String, Integer> map, String url, int newScore) {
        if (url == null || url.length() < 5) {
            return;
        }

        map.merge(url, newScore, Math::max);
    }

    private static int parseDimension(String dim) {
        if (dim == null || dim.isBlank()) {
            return 0;
        }

        try {
            return Integer.parseInt(dim.replaceAll("[^0-9]", ""));
        } catch (Exception e) {
            return 0;
        }
    }

    private static int parseStyleDimension(String style, String prop) {
        if (style == null || style.isBlank()) {
            return 0;
        }

        try {
            Matcher m = Pattern.compile(prop + "\\s*:\\s*([0-9]+)px", Pattern.CASE_INSENSITIVE).matcher(style);
            if (m.find()) {
                return Integer.parseInt(m.group(1));
            }
        } catch (Exception e) {

        }

        return 0;
    }

    private static boolean isInHeader(Element el) {
        return el.parents().stream().anyMatch(p ->
                p.tagName().equals("header") ||
                        p.className().toLowerCase().contains("header") ||
                        p.className().toLowerCase().contains("navbar") ||
                        p.id().toLowerCase().contains("header")
        );
    }

    private static boolean isValidExtension(String url) {
        return isImageFile(url);
    }

    private static boolean isImageFile(String url) {
        if (url == null) {
            return false;
        }

        String u = url.toLowerCase().split("\\?")[0];
        return u.endsWith(".png") || u.endsWith(".jpg") || u.endsWith(".jpeg") ||
                u.endsWith(".svg") || u.endsWith(".webp") || u.endsWith(".ico");
    }

    private static boolean isOrg(String type) {
        return "Organization".equalsIgnoreCase(type) || "Corporation".equalsIgnoreCase(type);
    }

    private static String normalize(String d) {
        return d.startsWith("http") ? d : "https://" + d;
    }

    private static void scanMetaTags(Document doc, Map<String, Integer> candidates) {
        for (Element link : doc.select("link[rel='apple-touch-icon'], link[rel='apple-touch-icon-precomposed']")) {
            String url = link.attr("href");
            processAndAdd(url, doc, candidates, 180);
        }

        for (Element meta : doc.select("meta[property='og:image'], meta[name='twitter:image']")) {
            String url = meta.attr("content");
            processAndAdd(url, doc, candidates, 120);
        }
    }

    private static void trustAllCertificates() {
        try {
            TrustManager[] trustAllCerts = new TrustManager[]{new X509TrustManager() {
                public X509Certificate[] getAcceptedIssuers() { return null; }
                public void checkClientTrusted(X509Certificate[] certs, String authType) {}
                public void checkServerTrusted(X509Certificate[] certs, String authType) {}
            }};
            SSLContext sc = SSLContext.getInstance("SSL");
            sc.init(null, trustAllCerts, new java.security.SecureRandom());
            HttpsURLConnection.setDefaultSSLSocketFactory(sc.getSocketFactory());
            HttpsURLConnection.setDefaultHostnameVerifier((hostname, session) -> true);
        } catch (Exception e) {}
    }
}