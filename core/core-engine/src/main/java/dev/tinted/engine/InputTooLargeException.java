package dev.tinted.engine;

/** The input is over the policy's {@code maxInputBytes}. It was not scanned. */
public final class InputTooLargeException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public InputTooLargeException(int limitBytes) {
    super("input is larger than " + limitBytes + " bytes");
  }
}
