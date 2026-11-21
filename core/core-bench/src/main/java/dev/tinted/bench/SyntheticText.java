package dev.tinted.bench;

import java.util.SplittableRandom;

/**
 * Code-like text for the benchmarks, built at run time and never written anywhere. Random bytes
 * rarely hit a rule keyword, which would make the keyword prefilter look better than it is, so this
 * reads like a config and source file: identifiers, assignments, comments, braces.
 */
public final class SyntheticText {
  private static final String[] WORDS = {
    "config", "client", "request", "response", "handler", "timeout", "retry", "buffer",
    "session", "index", "value", "result", "options", "status", "region", "endpoint",
  };

  /** The alphabet of the AWS key rule: upper-case letters and the digits 2 to 7. */
  private static final String AWS_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

  private SyntheticText() {}

  /**
   * @param findings {@code none} for plain code, {@code dense} for a fake key on every tenth line,
   *     {@code sparse} for one key in the whole text
   */
  public static String generate(int bytes, String findings, long seed) {
    SplittableRandom random = new SplittableRandom(seed);
    StringBuilder out = new StringBuilder(bytes + 128);
    int line = 0;
    boolean sparseDone = false;
    while (out.length() < bytes) {
      line++;
      boolean key =
          switch (findings) {
            case "dense" -> line % 10 == 0;
            case "sparse" -> !sparseDone && out.length() > bytes / 2;
            default -> false;
          };
      if (key) {
        sparseDone = true;
        out.append("AWS_ACCESS_KEY_ID=AKIA");
        for (int i = 0; i < 16; i++) {
          out.append(AWS_ALPHABET.charAt(random.nextInt(AWS_ALPHABET.length())));
        }
        out.append('\n');
      } else {
        appendCodeLine(out, random);
      }
    }
    out.setLength(bytes);
    return out.toString();
  }

  private static void appendCodeLine(StringBuilder out, SplittableRandom random) {
    switch (random.nextInt(5)) {
      case 0 ->
          out.append("// ").append(word(random)).append(' ').append(word(random)).append('\n');
      case 1 ->
          out.append("const ")
              .append(word(random))
              .append(" = ")
              .append(word(random))
              .append('.')
              .append(word(random))
              .append("(")
              .append(random.nextInt(1000))
              .append(");\n");
      case 2 ->
          out.append("  ")
              .append(word(random))
              .append(": ")
              .append(random.nextInt(65536))
              .append(",\n");
      case 3 -> out.append("}\n\nfunction ").append(word(random)).append("() {\n");
      default ->
          out.append("  if (")
              .append(word(random))
              .append(" > ")
              .append(random.nextInt(100))
              .append(") return ")
              .append(word(random))
              .append(";\n");
    }
  }

  private static String word(SplittableRandom random) {
    return WORDS[random.nextInt(WORDS.length)];
  }
}
