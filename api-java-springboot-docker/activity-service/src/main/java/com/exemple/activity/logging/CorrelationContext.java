package com.exemple.activity.logging;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Pattern;

public final class CorrelationContext {

    public static final String HEADER = "X-Correlation-ID";
    public static final String MDC_KEY = "correlationId";
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private CorrelationContext() {
    }

    public static String validOrNew(String value) {
        return value != null && UUID_PATTERN.matcher(value).matches()
                ? value.toLowerCase(java.util.Locale.ROOT) : UUID.randomUUID().toString();
    }

    public static String fromHeader(byte[] value) {
        return validOrNew(value != null && value.length == 36
                ? new String(value, StandardCharsets.US_ASCII) : null);
    }
}
