package dev.tinted.engine.model;

/** How damaging a leaked value is. Rules assign it, policies act on it. */
public enum Severity {
  LOW,
  MEDIUM,
  HIGH,
  CRITICAL
}
