package com.tag.stocktrading.features;

public record Features(
    double newsPulse,     // 0..1
    double socialPulse,   // 0..1
    double momentum,      // 0..1
    double volSurge,      // 0..1
    int headlineCount48h, // raw headline count (for gating)
    int socialVolume      // raw mention volume
) {}
