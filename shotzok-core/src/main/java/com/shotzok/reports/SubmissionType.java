package com.shotzok.reports;

enum SubmissionType {
    REPORT("RPT", "report"),
    BUG("BUG", "bug");

    private final String idPrefix;
    private final String configKey;

    SubmissionType(String idPrefix, String configKey) {
        this.idPrefix = idPrefix;
        this.configKey = configKey;
    }

    String idPrefix() {
        return idPrefix;
    }

    String configKey() {
        return configKey;
    }
}
