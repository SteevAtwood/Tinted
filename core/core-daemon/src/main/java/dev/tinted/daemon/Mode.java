package dev.tinted.daemon;

/** Whether the daemon scans. When {@code OFF}, every check returns {@code ALLOW} unscanned. */
public enum Mode {
  ON,
  OFF
}
