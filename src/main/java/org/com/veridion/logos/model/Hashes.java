package org.com.veridion.logos.model;

/**
 * Data Transfer Object (DTO) to hold the various perceptual hashes of an image.
 * <p>
 * This class stores the raw long values for different hashing algorithms:
 * <ul>
 * <li><b>p</b>: Perceptual Hash</li>
 * <li><b>d</b>: Difference Hash</li>
 * <li><b>a</b>: Average Hash</li>
 * <li><b>m</b>: Median Hash</li>
 * <li><b>c</b>: Color Hash</li>
 * </ul>
 */
public class Hashes {
    public final long p;
    public final long d;
    public final long a;
    public final long m;
    public final long c;

    public Hashes(long p, long d, long a, long m, long c) {
        this.p = p;
        this.d = d;
        this.a = a;
        this.m = m;
        this.c = c;
    }
}