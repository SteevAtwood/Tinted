package dev.tinted.cli;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.dataformat.toml.TomlMapper;
import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import dev.tinted.engine.detection.Allowlist;
import dev.tinted.engine.detection.Rule;
import dev.tinted.engine.detection.RuleSet;
import dev.tinted.engine.detection.RuleSetException;
import dev.tinted.engine.model.Severity;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.TreeMap;

/**
 * Build-time conversion of the vendored gitleaks config into the rule file the engine loads. The
 * inputs and the output are all committed files, so a run is byte-identical for the same inputs.
 */
final class RulesImport {
  private static final String GITLEAKS = "gitleaks.toml";
  private static final String CURATED = "tinted-curated.json";
  private static final String META = "tinted-rule-meta.json";
  private static final String OUTPUT = "tinted-rules.json";
  private static final String REPORT = "import-report.txt";
  private static final int MAX_NAME_LENGTH = 24;
  private static final Set<String> TOP_KEYS = Set.of("title", "minVersion", "allowlist", "rules");
  private static final Set<String> RULE_KEYS =
      Set.of(
          "id", "description", "regex", "path", "entropy", "keywords", "secretGroup", "allowlists");
  private static final Set<String> ALLOWLIST_KEYS =
      Set.of("description", "regexTarget", "regexes", "stopwords", "paths", "commits", "condition");

  private static final Map<String, String> UPPERCASE_WORDS =
      Map.ofEntries(
          Map.entry("api", "API"),
          Map.entry("aws", "AWS"),
          Map.entry("gcp", "GCP"),
          Map.entry("jwt", "JWT"),
          Map.entry("pat", "PAT"),
          Map.entry("url", "URL"),
          Map.entry("ssh", "SSH"),
          Map.entry("npm", "npm"),
          Map.entry("id", "ID"));

  private static final JsonMapper JSON =
      JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

  private RulesImport() {}

  /** The import cannot finish. Messages name a file or a rule id. */
  static final class ImportException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    ImportException(String message) {
      super(message);
    }
  }

  record Summary(int total, int imported, int skipped, int curated) {
    @Override
    public String toString() {
      return "gitleaks rules: %d, imported: %d, skipped: %d, curated: %d"
          .formatted(total, imported, skipped, curated);
    }
  }

  private record Meta(
      Upstream upstream,
      Defaults defaults,
      Map<String, String> exclude,
      Map<String, String> inherit,
      Map<String, String> globalRegexOverrides,
      Map<String, RuleMeta> rules) {}

  private record Upstream(String repository, String commit, String date) {}

  private record Defaults(String category, Severity severity) {}

  /**
   * @param wholeMatch the secret is everything the regex matched, not its first capture group
   */
  private record RuleMeta(
      String name, String category, Severity severity, List<String> keywords, Boolean wholeMatch) {}

  private record Curated(int version, List<Rule> rules) {}

  private record Output(int version, List<Allowlist> globalAllowlists, List<Rule> rules) {}

  static Summary run(Path dir) {
    try {
      JsonNode gitleaks = new TomlMapper().readTree(dir.resolve(GITLEAKS).toFile());
      Meta meta = JSON.readValue(dir.resolve(META).toFile(), Meta.class);
      Curated curated = JSON.readValue(dir.resolve(CURATED).toFile(), Curated.class);
      if (meta.upstream() == null
          || meta.defaults() == null
          || meta.exclude() == null
          || meta.inherit() == null
          || meta.globalRegexOverrides() == null
          || meta.rules() == null) {
        throw new ImportException(META + " is missing a section");
      }
      if (curated.rules() == null) {
        throw new ImportException(CURATED + " has no rules");
      }
      checkKnownKeys(gitleaks);
      return convert(gitleaks, meta, curated, dir);
    } catch (JacksonException e) {
      throw new ImportException("an input file is not valid: " + e.getClass().getSimpleName());
    } catch (IOException e) {
      throw new ImportException("cannot read or write the rule files in " + dir);
    }
  }

  private static Summary convert(JsonNode gitleaks, Meta meta, Curated curated, Path dir)
      throws IOException {
    Set<String> curatedIds = new HashSet<>();
    curated.rules().forEach(rule -> curatedIds.add(rule.id()));
    Map<String, List<Allowlist>> upstreamAllowlists = new TreeMap<>();
    List<String> notes = new ArrayList<>();
    for (JsonNode node : gitleaks.path("rules")) {
      upstreamAllowlists.put(
          node.path("id").asText(), allowlists(node.path("id").asText(), node, notes));
    }

    Map<String, Rule> imported = new TreeMap<>();
    Map<String, String> skipped = new TreeMap<>();
    List<String> pathDropped = new ArrayList<>();
    for (JsonNode node : gitleaks.path("rules")) {
      String id = node.path("id").asText();
      String reason = skipReason(id, node, meta, curatedIds);
      if (reason != null) {
        skipped.put(id, reason);
        continue;
      }
      if (node.hasNonNull("path")) {
        pathDropped.add(id);
      }
      imported.put(id, toRule(id, node, meta, upstreamAllowlists.get(id)));
    }

    List<Rule> rules = new ArrayList<>();
    for (Rule rule : curated.rules()) {
      rules.add(withInheritedAllowlists(rule, meta, upstreamAllowlists));
    }
    rules.addAll(imported.values());

    List<Allowlist> global = globalAllowlists(gitleaks.path("allowlist"), meta, notes);
    write(dir.resolve(OUTPUT), new Output(1, global, rules));
    Summary summary =
        new Summary(
            gitleaks.path("rules").size(), imported.size(), skipped.size(), curatedIds.size());
    Files.writeString(
        dir.resolve(REPORT),
        report(summary, meta, skipped, pathDropped, notes),
        StandardCharsets.UTF_8);
    return summary;
  }

  private static String skipReason(String id, JsonNode node, Meta meta, Set<String> curatedIds) {
    if (curatedIds.contains(id)) {
      return "replaced by the curated rule of the same id";
    }
    if (meta.exclude().containsKey(id)) {
      return "excluded: " + meta.exclude().get(id);
    }
    if (!node.hasNonNull("regex")) {
      return "path-only, does not apply to clipboard text";
    }
    return compiles(node.path("regex").asText()) ? null : "regex does not compile in RE2/J";
  }

  private static boolean compiles(String regex) {
    try {
      Pattern.compile(regex);
      return true;
    } catch (PatternSyntaxException e) {
      return false;
    }
  }

  private static Rule toRule(String id, JsonNode node, Meta meta, List<Allowlist> allowlists) {
    RuleMeta custom = meta.rules().get(id);
    String regex = node.path("regex").asText();
    int secretGroup = node.path("secretGroup").asInt(0);
    if (custom != null && Boolean.TRUE.equals(custom.wholeMatch())) {
      if (secretGroup != 0) {
        throw new ImportException("rule " + id + " sets both wholeMatch and a secret group");
      }
      // One group around everything, so the engine needs no second meaning for group 0.
      regex = "(" + regex + ")";
      secretGroup = 1;
    } else if (secretGroup == 0 && hasPartialGroup(regex)) {
      throw new ImportException(
          "rule "
              + id
              + " has a named or repeated capture group, so its first group is not the secret:"
              + " set wholeMatch for it in "
              + META);
    }
    return new Rule(
        id,
        custom != null && custom.name() != null ? custom.name() : nameFromId(id),
        node.path("description").asText(),
        regex,
        secretGroup,
        custom != null && custom.keywords() != null
            ? custom.keywords()
            : lowercase(strings(node.path("keywords"))),
        node.path("entropy").asDouble(0),
        custom != null && custom.category() != null
            ? custom.category()
            : meta.defaults().category(),
        custom != null && custom.severity() != null
            ? custom.severity()
            : meta.defaults().severity(),
        "gitleaks",
        allowlists);
  }

  /**
   * Upstream reports the whole match and only names a part of it as the secret, so a rule can leave
   * group 0 while its first group is a label or one round of a repetition. Tinted replaces the
   * group, and would leave the rest of such a secret in place. True when a capture group is named
   * or directly repeated.
   */
  static boolean hasPartialGroup(String regex) {
    Deque<Boolean> capturing = new ArrayDeque<>();
    boolean inClass = false;
    for (int i = 0; i < regex.length(); i++) {
      char c = regex.charAt(i);
      if (c == '\\') {
        i++;
      } else if (inClass) {
        inClass = c != ']';
      } else if (c == '[') {
        inClass = true;
        // A bracket right after the opening one, or after its negation, is a literal.
        if (regex.startsWith("^", i + 1)) {
          i++;
        }
        if (regex.startsWith("]", i + 1)) {
          i++;
        }
      } else if (c == '(') {
        boolean named = regex.startsWith("(?P<", i);
        if (named) {
          return true;
        }
        capturing.push(!regex.startsWith("(?", i));
      } else if (c == ')' && !capturing.isEmpty() && capturing.pop()) {
        char next = i + 1 < regex.length() ? regex.charAt(i + 1) : ' ';
        if (next == '{' || next == '*' || next == '+') {
          return true;
        }
      }
    }
    return false;
  }

  private static Rule withInheritedAllowlists(
      Rule rule, Meta meta, Map<String, List<Allowlist>> upstream) {
    List<Allowlist> merged = new ArrayList<>(rule.allowlists());
    // Upstream stopwords are tuned for scanning whole repositories. Curated rules have narrower key
    // names and a paste has few candidates, so words like "admin" must not hide a real password.
    String from =
        meta.inherit().getOrDefault(rule.id(), upstream.containsKey(rule.id()) ? rule.id() : null);
    if (from != null) {
      if (!upstream.containsKey(from)) {
        throw new ImportException("rule " + rule.id() + " inherits from unknown rule " + from);
      }
      for (Allowlist list : upstream.get(from)) {
        if (!list.regexes().isEmpty()) {
          merged.add(new Allowlist(list.target(), list.regexes(), List.of()));
        }
      }
    }
    return new Rule(
        rule.id(),
        rule.name(),
        rule.description(),
        rule.regex(),
        rule.secretGroup(),
        rule.keywords(),
        rule.entropy(),
        rule.category(),
        rule.severity(),
        rule.source(),
        merged);
  }

  private static List<Allowlist> allowlists(String id, JsonNode rule, List<String> notes) {
    List<Allowlist> result = new ArrayList<>();
    for (JsonNode node : rule.path("allowlists")) {
      Allowlist list = toAllowlist(id, node, notes);
      if (list != null) {
        result.add(list);
      }
    }
    return result;
  }

  private static List<Allowlist> globalAllowlists(JsonNode node, Meta meta, List<String> notes) {
    Allowlist list = toAllowlist("global", node, notes);
    if (list == null) {
      return List.of();
    }
    List<String> regexes = new ArrayList<>();
    for (String regex : list.regexes()) {
      String replacement = meta.globalRegexOverrides().get(regex);
      if (replacement != null) {
        notes.add("global: replaced an upstream regex, see globalRegexOverrides in " + META);
      }
      regexes.add(replacement != null ? replacement : regex);
    }
    return List.of(new Allowlist(list.target(), regexes, list.stopwords()));
  }

  /** A key this converter does not know could change what a rule means, so it stops the import. */
  private static void checkKnownKeys(JsonNode gitleaks) {
    checkKeys("config", gitleaks, TOP_KEYS);
    checkKeys("global allowlist", gitleaks.path("allowlist"), ALLOWLIST_KEYS);
    for (JsonNode rule : gitleaks.path("rules")) {
      String id = rule.path("id").asText();
      checkKeys("rule " + id, rule, RULE_KEYS);
      for (JsonNode allowlist : rule.path("allowlists")) {
        checkKeys("allowlist of " + id, allowlist, ALLOWLIST_KEYS);
        String condition = allowlist.path("condition").asText("OR");
        if (!condition.equals("OR") && !condition.equals("AND")) {
          throw new ImportException("allowlist of " + id + " has an unknown condition");
        }
      }
    }
  }

  private static void checkKeys(String owner, JsonNode node, Set<String> known) {
    node.fieldNames()
        .forEachRemaining(
            key -> {
              if (!known.contains(key)) {
                throw new ImportException(owner + " has an unknown key, review the converter");
              }
            });
  }

  /**
   * Paths and commits mean nothing for clipboard text, so only regexes and stopwords carry over.
   */
  private static Allowlist toAllowlist(String owner, JsonNode node, List<String> notes) {
    if (node.path("condition").asText("OR").equalsIgnoreCase("AND")) {
      notes.add(owner + ": dropped an AND allowlist, its other condition is a path or commit");
      return null;
    }
    List<String> regexes = new ArrayList<>();
    for (String regex : strings(node.path("regexes"))) {
      if (compiles(regex)) {
        regexes.add(regex);
      } else {
        notes.add(owner + ": dropped an allowlist regex RE2/J cannot compile");
      }
    }
    List<String> stopwords = lowercase(strings(node.path("stopwords")));
    if (regexes.isEmpty() && stopwords.isEmpty()) {
      return null;
    }
    return new Allowlist(node.path("regexTarget").asText(Allowlist.SECRET), regexes, stopwords);
  }

  private static List<String> strings(JsonNode array) {
    List<String> values = new ArrayList<>();
    array.forEach(value -> values.add(value.asText()));
    return values;
  }

  private static List<String> lowercase(List<String> values) {
    return values.stream().map(value -> value.toLowerCase(Locale.ROOT)).toList();
  }

  /** {@code adafruit-api-key} becomes {@code Adafruit API key}, cut on a word to fit the UI. */
  static String nameFromId(String id) {
    StringBuilder name = new StringBuilder();
    for (StringTokenizer words = new StringTokenizer(id, "-"); words.hasMoreTokens(); ) {
      String word = words.nextToken();
      String shown = UPPERCASE_WORDS.getOrDefault(word, word);
      if (name.isEmpty() && shown.equals(word)) {
        shown = word.substring(0, 1).toUpperCase(Locale.ROOT) + word.substring(1);
      }
      int separator = name.isEmpty() ? 0 : 1;
      if (name.length() + separator + shown.length() > MAX_NAME_LENGTH) {
        break;
      }
      name.append(separator == 1 ? " " : "").append(shown);
    }
    if (name.isEmpty()) {
      name.append(id, 0, MAX_NAME_LENGTH);
    }
    return name.toString();
  }

  private static void write(Path file, Output output) throws IOException {
    DefaultPrettyPrinter printer = new DefaultPrettyPrinter();
    DefaultIndenter indenter = new DefaultIndenter("  ", "\n");
    printer.indentObjectsWith(indenter);
    printer.indentArraysWith(indenter);
    String json = JSON.writer(printer).writeValueAsString(output) + "\n";
    try {
      RuleSet.load(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    } catch (RuleSetException e) {
      // Nothing is written, so a bad curated rule cannot reach the engine.
      throw new ImportException(e.getMessage());
    }
    Files.writeString(file, json, StandardCharsets.UTF_8);
  }

  private static String report(
      Summary summary,
      Meta meta,
      Map<String, String> skipped,
      List<String> pathDropped,
      List<String> notes) {
    StringBuilder report = new StringBuilder();
    report.append("Generated by `tinted rules import`. Do not edit.\n\n");
    report.append("upstream: ").append(meta.upstream().repository()).append('\n');
    report.append("commit: ").append(meta.upstream().commit()).append('\n');
    report.append("date: ").append(meta.upstream().date()).append("\n\n");
    report.append(summary).append("\n\nskipped:\n");
    skipped.forEach(
        (id, reason) -> report.append("  ").append(id).append(": ").append(reason).append('\n'));
    report.append("\npath condition dropped, regex kept:\n");
    pathDropped.stream().sorted().forEach(id -> report.append("  ").append(id).append('\n'));
    report.append("\nnotes:\n");
    notes.stream().sorted().forEach(note -> report.append("  ").append(note).append('\n'));
    return report.toString();
  }
}
