package dev.tinted.daemon;

/** Another daemon holds the lock in this data directory. */
public final class AlreadyRunningException extends Exception {
  private static final long serialVersionUID = 1L;

  AlreadyRunningException() {
    super("another daemon is already running");
  }
}
