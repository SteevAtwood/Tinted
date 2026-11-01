package dev.tinted.engine.policy;

/** One problem in a policy file: a JSON pointer and a fixed description, never the value. */
public record PolicyError(String path, String problem) {
  @Override
  public String toString() {
    return path.isEmpty() ? problem : path + ": " + problem;
  }
}
