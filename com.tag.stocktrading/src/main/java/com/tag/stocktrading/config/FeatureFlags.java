package com.tag.stocktrading.config;

public record FeatureFlags(
        boolean enableNews,
        boolean enableSocial,
        boolean enableTa,
        boolean enableDb,
        boolean enableCsv,
        boolean enableSlack
) {
    public static FeatureFlags fromEnv() {
        return new FeatureFlags(
                bool("ENABLE_NEWS", true),
                bool("ENABLE_SOCIAL", true),
                bool("ENABLE_TA", true),
                bool("ENABLE_DB", true),
                bool("ENABLE_CSV", false),
                bool("ENABLE_SLACK", false)
        );
    }
    private static boolean bool(String key, boolean def) {
        String v = System.getenv(key);
        return v == null ? def : Boolean.parseBoolean(v);
    }
}
