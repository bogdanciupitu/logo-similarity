package org.com.veridion.logos.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Data Transfer Object (DTO) representing a processed logo with its computed image hashes.
 * <p>
 * This class serves as the output of the hashing stage and the input for the clustering stage.
 * It encapsulates the domain metadata and the distinct visual fingerprints (hashes) of the logo image.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class HashedLogo {

    /**
     * The business domain name associated with the logo (e.g., "google.com").
     */
    @JsonProperty("domain")
    private String domain;

    /**
     * The absolute URL from which the logo image was downloaded.
     */
    @JsonProperty("logoUrl")
    private String logoUrl;

    /**
     * Perceptual Hash (pHash).
     * Primary hash used for visual similarity. Resistant to scaling, aspect ratio changes,
     * and minor color/brightness adjustments.
     */
    @JsonProperty("phash")
    private long pHash;

    /**
     * Difference Hash (dHash).
     * Represents the gradient structure (edges) of the image.
     * Used for verifying structural similarity when pHash is close but not identical.
     */
    @JsonProperty("dhash")
    private long dHash;

    /**
     * Average Hash (aHash).
     * Calculated based on the average pixel brightness. Fast but less robust to high-frequency noise.
     */
    @JsonProperty("ahash")
    private long aHash;

    /**
     * Median Hash (mHash).
     * Similar to aHash but uses the median pixel value, making it more robust to outliers.
     */
    @JsonProperty("mhash")
    private long mHash;

    /**
     * Color Hash (cHash).
     * Represents the simplified color palette of the image.
     * Useful for filtering out logos that have similar shapes but completely different colors.
     */
    @JsonProperty("chash")
    private long cHash;
}