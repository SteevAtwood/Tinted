package dev.tinted.engine.detection;

/** A scan stopped early. Its result is unknown and must never be read as "no findings". */
public final class ScanInterruptedException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public ScanInterruptedException() {
    super("scan interrupted");
  }
}
