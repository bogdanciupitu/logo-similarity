# Veridion Engineering Challenge: Logo Similarity
This repository contains the solution for Challenge #1: Logo Similarity.

The goal was to match and group websites based on the visual similarity of their logos,
without relying on traditional Machine Learning clustering algorithms (like DBSCAN or K-Means).

## The Approach: "Scale & Heuristics"
To tackle the requirement of potentially processing billions of records,
I chose Apache Flink. While a simple script could handle the sample dataset,
Flink provides the parallelism, async I/O capabilities,
and backpressure handling necessary for a production-grade scraping and hashing pipeline.

## Core Logic & Architecture
This solution moves beyond simple scraping by implementing a fault-tolerant pipeline
that prioritizes high-quality data extraction over simple availability.

### Robust Request Strategy
Extracting data from thousands of domains requires handling network instability and anti-bot measures.

Browser Mimicry: We use Jsoup with a full set of browser headers (User-Agent, Accept-Language, Sec-Fetch-*)
to bypass basic WAFs (Web Application Firewalls) that typically block standard Java HTTP clients.

Smart Fallback: If a website is unreachable, times out, or blocks our request (HTTP 403/429),
the pipeline automatically falls back to Google's S2 Favicon Service. This ensures we capture a
valid logo for the domain even if the site itself is unscrapeable.

Async I/O: Network operations are handled asynchronously using Flink's AsyncDataStream,
allowing the CPU to process hashes for other records while waiting for HTTP responses.

### Heuristic Extraction Engine
We don't just grab the first <img> tag found. The extractor builds a list of candidates and scores them to find the true logo:

JSON-LD Structured Data: (Highest Priority) Parsed for Schema.org/Organization logo fields.
Meta Tags: Checks og:image, twitter:image, and apple-touch-icon.
DOM Context Analysis:
Boosters: Images inside <header> or <nav>, filenames containing "logo", "brand", or the domain name.
Penalties: Generic keywords ("partner", "sponsor", "payment"), tracking pixels (1x1), or layout spacers.
Format Agnostic: We handle standard raster images (PNG/JPG) and fully render Vector (SVG)
logos to PNGs using Apache Batik, including safeguards for malformed SVG XML (e.g., stroke=null errors).

### Visual Fingerprinting (Hashing)
Once an image is secured, we convert it into a comparable numerical fingerprint:

Normalization: Images are resized to 64x64 pixels and background transparency
is standardized (replaced with light gray) to prevent hash drift.
Perceptual Hashing (pHash): Unlike cryptographic hashes (MD5),
pHash generates similar values for visually similar images. It survives compression artifacts,
format changes, and slight resizing.
Hamming Distance: Similarity is measured by the number of different bits between two hashes.

### Clustering (Union-Find)
We treat the clustering problem as a graph connectivity problem using a Disjoint Set (Union-Find)
data structure.Strict Visual Grouping: We iterate through the dataset and calculate the Hamming distance
between logos.Thresholding: If two logos have a distance below a strict threshold (e.g., <= 7 bits),
they are considered "visually identical" and unioned into the same cluster.Efficiency: This approach is significantly
faster than O(N²) all-pairs comparison for large datasets and avoids the complexity of training ML models.

## Tech Stack
### Language: Java 17
### Stream Processing: Apache Flink 2.0.0

### Web Scraping & Parsing:
Jsoup 1.17.2 - Robust HTML parsing and DOM traversal.
Apache HttpClient 5 - Low-level HTTP networking.

### Image Processing & Hashing:
JImageHash 1.0.0 - Perceptual hashing algorithms (pHash, dHash).
Apache Batik 1.17 - SVG to PNG transcoding/rendering.
TwelveMonkeys ImageIO - Extended support for modern image formats (WebP, JPEG).

### Data Serialization & Storage:
Apache Parquet 1.13 - Columnar storage format for efficient input reading.
Apache Avro 1.11 - Compact binary serialization schema.
Jackson - JSON serialization/deserialization.

### Build Tool: Maven (Shade Plugin for fat JAR creation).

### Utilities: Project Lombok (Boilerplate reduction), SLF4J/Logback (Logging).

## Results & Performance
The solution processes the provided dataset with a success rate exceeding the 97% requirement.

LOGO STATISTICS
=================================================
INPUT STATS:
• Raw Records (Parquet): 4384
• Unique Domains:        3416

SOURCES (Unique):
• Direct Extraction:     2720
• Google Favicon:        696

FORMATS (Unique):
• SVG:                   833
• PNG:                   1491
• JPG:                   218
• WEBP:                  152
• ICO/Other:             722

STATUS:
• Valid Hash:            3345
• Errors (-1):           71
=================================================

[16:11:11] INFO  Clustering Prep: Valid=3345 | Errors(-1)=71 | Garbage(Entropy<8)=0
[16:11:11] INFO  Phase 1 (Visual Strict) clusters: 1174
[16:11:12] INFO  Added ERROR cluster with 71 items.
[16:11:12] INFO  JSON written to: output/logo_clusters/clusters.json
[16:11:12] INFO  CSV written to: output/logo_clusters/clusters.csv
[16:11:12] INFO  FULL JOB COMPLETED successfully in 389 seconds.

## Analysis
Total Unique Domains: 3416
Successfully Hashed: 3345
Success Rate: 97.92% (Exceeds the 97% target).
Processing Time: ~6.5 minutes (Including network latency for scraping).

### Note:
The IllegalStateException: MiniCluster warnings in the logs are due to the Flink Iterator
checking job status during the rapid shutdown sequence of the local MiniCluster.
They do not affect data integrity, as the results are collected successfully before shutdown.

## Flink Dashboard (Observability)
The pipeline utilizes Async I/O to handle network-bound scraping tasks efficiently without blocking CPU threads.

![Flink Job Graph](screenshots/Fig1.png)
*Figure 1: The Flink Job Graph showing the directed acyclic graph (DAG) of operators.*

The job effectively saturates the available task slots (Parallelism: 12), ensuring high throughput.
The Task Managers show high CPU engagement, proving that the Async I/O operators are correctly feeding data to the hashing logic without bottlenecks.

![CPU Usage](screenshots/Fig2.png)
*Figure 2: CPU utilization across task slots.*

#### Memory Management
Flink's memory management handles the large state required for deduplication and buffering async requests.

![Memory Usage](screenshots/Fig3.png)
*Figure 3: Heap and Managed Memory usage during peak processing.*

#### Job Metrics
Real-time metrics showing the flow of records through the pipeline.

![Job Metrics](screenshots/Fig4.png)
*Figure 4: Data stream metrics showing record processing rates.*

## How to Run
Prerequisites: Java 17+, Maven.
Place Data: Ensure logos.snappy.parquet is in the input/ directory.
### Build:
    mvn clean package
### Run:
    java -jar target/logo-similarity-1.0-SNAPSHOT.jar

Output: Check output/logo_clusters/ for clusters.json and clusters.csv.