package dev.tinted.engine.detection;

/** What a detector reports: spans in the input, never the text itself. */
public record RawMatch(String ruleId, int start, int end, int secretStart, int secretEnd) {}
