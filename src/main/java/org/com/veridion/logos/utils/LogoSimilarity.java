package org.com.veridion.logos.utils;

import org.com.veridion.logos.model.HashedLogo;

/**
 * Utility class for comparing HashedLogo objects based on their perceptual hashes.
 */
public class LogoSimilarity {

    // Thresholds for similarity
    // 7 bits difference is generally considered "visually identical" for logos.
    private static final int PHASH_THRESHOLD_STRICT = 7;

    // 10 bits allows for slight variations, but requires confirmation from dHash (structure).
    private static final int PHASH_THRESHOLD_LOOSE = 10;

    // dHash check ensures the structural gradient is preserved.
    private static final int DHASH_CONFIRMATION_THRESHOLD = 7;

    /**
     * Determines if two logos are visually similar using a strict approach.
     * This is used in the first phase of clustering where brand names are ignored.
     *
     * @param logoA The first logo.
     * @param logoB The second logo.
     * @return true if the logos are visually similar enough to be clustered together.
     */
    public static boolean isSimilar(HashedLogo logoA, HashedLogo logoB) {
        long pHashA = logoA.getPHash();
        long pHashB = logoB.getPHash();

        if (!isValidHash(pHashA) || !isValidHash(pHashB)) {
            return false;
        }

        int pHashDistance = Long.bitCount(pHashA ^ pHashB);

        // Case 1: Extremely close match (almost identical)
        if (pHashDistance <= PHASH_THRESHOLD_STRICT) {
            return true;
        }

        // Case 2: Close match, but requires structural confirmation (dHash)
        if (pHashDistance <= PHASH_THRESHOLD_LOOSE) {
            long dHashA = logoA.getDHash();
            long dHashB = logoB.getDHash();

            if (!isValidHash(dHashA) || !isValidHash(dHashB)) {
                return false;
            }

            int dHashDistance = Long.bitCount(dHashA ^ dHashB);

            // If the structure is also very similar, we accept the match
            if (dHashDistance <= DHASH_CONFIRMATION_THRESHOLD) {
                return true;
            }
        }

        return false;
    }

    private static boolean isValidHash(long hash) {
        return hash != 0 && hash != -1;
    }
}