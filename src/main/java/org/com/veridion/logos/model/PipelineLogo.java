package org.com.veridion.logos.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Intermediate Data Transfer Object (DTO) used within the Flink pipeline.
 * <p>
 * This class represents a logo candidate as it flows through the various stages
 * of the pipeline (e.g., extraction, refinement, hashing).
 * It acts as a lightweight container for the domain metadata and the URL of the logo image.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class PipelineLogo {

    /**
     * The business domain name associated with this logo (e.g., "veridion.com").
     * This serves as the primary key for grouping and deduplication in the pipeline.
     */
    public String domain;

    /**
     * The absolute URL of the logo image found during the scraping or refinement process.
     * This field may be null initially and populated later in the pipeline.
     */
    public String logoUrl;

    /**
     * Metadata indicating the origin source of this logo URL.
     * Common values: "INITIAL" (input), "HTML_SMART" (scraped), "GOOGLE_FAVICON" (fallback).
     */
    public String source;

    /**
     * Default constructor required for JSON serialization/deserialization frameworks.
     */
    public PipelineLogo() {
    }

    /**
     * Constructs a new PipelineLogo with the specified details.
     *
     * @param domain  The domain name of the company.
     * @param logoUrl The URL of the logo image.
     * @param source  The source identifier describing where this URL came from.
     */
    public PipelineLogo(String domain, String logoUrl, String source) {
        this.domain = domain;
        this.logoUrl = logoUrl;
        this.source = source;
    }
}