package dev.tinted.engine.detection;

/** A scan stopped early. Its result is unknown and must never be read as "no findings". */
public final class ScanInterruptedException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public ScanInterruptedException() {
    super("scan interrupted");
  }

  /** Leaves the interrupt flag set, because the caller that interrupted may want to see it. */
  public static void throwIfInterrupted() {
    if (Thread.currentThread().isInterrupted()) {
      throw new ScanInterruptedException();
    }
  }
}
