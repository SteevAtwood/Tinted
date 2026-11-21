package dev.tinted.engine.policy;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Fingerprints the user allowed while running, through the Allow this button. The policy file is
 * the user's own document and stays as written, so this is a layer beside it, not a change to it.
 * Safe to read from every scan thread while another thread adds to it.
 */
public final class RuntimeAllowlist {
  private final Set<String> fingerprints = ConcurrentHashMap.newKeySet();

  public RuntimeAllowlist() {}

  public RuntimeAllowlist(Set<String> initial) {
    fingerprints.addAll(initial);
  }

  /**
   * @return false when the fingerprint was already there
   */
  public boolean add(String fingerprint) {
    return fingerprints.add(fingerprint);
  }

  public boolean contains(String fingerprint) {
    return fingerprints.contains(fingerprint);
  }

  public Set<String> snapshot() {
    return Set.copyOf(fingerprints);
  }

  public int size() {
    return fingerprints.size();
  }

  @Override
  public String toString() {
    return "RuntimeAllowlist[size=" + fingerprints.size() + "]";
  }
}
