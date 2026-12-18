package dev.tinted.engine.detection;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import dev.tinted.engine.redaction.Placeholder;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Validated, compiled rules. Immutable and safe to share between threads. */
public final class RuleSet {
  private static final int MAX_NAME_LENGTH = 24;
  private static final String BUNDLED_RESOURCE = "/dev/tinted/engine/rules/tinted-rules.json";
  private static final Pattern RULE_ID = Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");

  private static final JsonMapper MAPPER =
      JsonMapper.builder()
          .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
          .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
          .build();

  private record RuleFile(int version, List<Allowlist> globalAllowlists, List<Rule> rules) {}

  record CompiledAllowlist(String target, List<Pattern> patterns, List<String> stopwords) {}

  record CompiledRule(Rule rule, Pattern pattern, List<CompiledAllowlist> allowlists) {}

  private final List<CompiledRule> compiled;
  private final List<CompiledAllowlist> globalAllowlist;
  private final Map<String, Rule> byId;
  private final Set<String> placeholderSlots;

  private RuleSet(List<CompiledRule> compiled, List<CompiledAllowlist> globalAllowlist) {
    this.compiled = List.copyOf(compiled);
    this.globalAllowlist = List.copyOf(globalAllowlist);
    this.placeholderSlots =
        compiled.stream()
            .map(c -> Placeholder.ruleSlot(c.rule().id()))
            .collect(Collectors.toUnmodifiableSet());
    this.byId =
        compiled.stream()
            .map(CompiledRule::rule)
            .collect(Collectors.toUnmodifiableMap(Rule::id, Function.identity()));
  }

  /** Loads the rule set bundled with the engine. */
  public static RuleSet bundled() {
    try (InputStream in = RuleSet.class.getResourceAsStream(BUNDLED_RESOURCE)) {
      if (in == null) {
        throw new RuleSetException("bundled rule file is missing");
      }
      return load(in);
    } catch (IOException e) {
      throw new RuleSetException("bundled rule file cannot be read");
    }
  }

  /**
   * Parses and validates a rule file. Jackson messages can quote the file, so they are dropped and
   * only the failing rule id and problem are reported.
   */
  public static RuleSet load(InputStream json) {
    RuleFile file;
    try {
      file = MAPPER.readValue(json, RuleFile.class);
    } catch (JacksonException e) {
      throw new RuleSetException("rule file is not valid: " + e.getClass().getSimpleName());
    } catch (IOException e) {
      throw new RuleSetException("rule file cannot be read");
    }
    if (file == null || file.version() != 1 || file.rules() == null) {
      throw new RuleSetException("rule file has an unsupported shape");
    }
    Set<String> seen = new HashSet<>();
    return new RuleSet(
        file.rules().stream()
            .map(
                rule -> {
                  CompiledRule compiled = compile(rule);
                  if (!seen.add(rule.id())) {
                    throw new RuleSetException("duplicate rule id " + rule.id());
                  }
                  return compiled;
                })
            .toList(),
        compileAllowlists("global", file.globalAllowlists()));
  }

  private static CompiledRule compile(Rule rule) {
    if (rule == null || rule.id() == null || !RULE_ID.matches(rule.id())) {
      throw new RuleSetException("rule has an invalid id");
    }
    String id = rule.id();
    if (rule.name() == null || rule.name().isBlank() || rule.name().length() > MAX_NAME_LENGTH) {
      throw new RuleSetException("rule " + id + " needs a name of at most 24 characters");
    }
    if (rule.regex() == null || rule.category() == null || rule.severity() == null) {
      throw new RuleSetException("rule " + id + " is missing regex, category, or severity");
    }
    if (rule.keywords() == null
        || rule.keywords().stream()
            .anyMatch(k -> k == null || !k.equals(k.toLowerCase(Locale.ROOT)))) {
      throw new RuleSetException("rule " + id + " needs lowercase keywords");
    }
    if (rule.entropy() < 0) {
      throw new RuleSetException("rule " + id + " has a negative entropy threshold");
    }
    Pattern pattern;
    try {
      pattern = Pattern.compile(rule.regex());
    } catch (PatternSyntaxException e) {
      throw new RuleSetException("rule " + id + " has a regex RE2/J cannot compile");
    }
    if (rule.secretGroup() < 0 || rule.secretGroup() > pattern.groupCount()) {
      throw new RuleSetException("rule " + id + " names a capture group that does not exist");
    }
    return new CompiledRule(rule, pattern, compileAllowlists(id, rule.allowlists()));
  }

  private static List<CompiledAllowlist> compileAllowlists(String owner, List<Allowlist> lists) {
    if (lists == null) {
      return List.of();
    }
    return lists.stream()
        .map(
            list -> {
              if (!Set.of(Allowlist.SECRET, Allowlist.MATCH, Allowlist.LINE)
                  .contains(list.target())) {
                throw new RuleSetException("allowlist of " + owner + " has an unknown target");
              }
              if (list.stopwords().stream().anyMatch(w -> !w.equals(w.toLowerCase(Locale.ROOT)))) {
                throw new RuleSetException("allowlist of " + owner + " needs lowercase stopwords");
              }
              return new CompiledAllowlist(
                  list.target(),
                  list.regexes().stream()
                      .map(regex -> compileAllowlistRegex(owner, regex))
                      .toList(),
                  list.stopwords());
            })
        .toList();
  }

  private static Pattern compileAllowlistRegex(String owner, String regex) {
    try {
      return Pattern.compile(regex);
    } catch (PatternSyntaxException e) {
      throw new RuleSetException("allowlist of " + owner + " has a regex RE2/J cannot compile");
    }
  }

  List<CompiledRule> compiled() {
    return compiled;
  }

  /** The rule slots a real placeholder can hold. */
  Set<String> placeholderSlots() {
    return placeholderSlots;
  }

  List<CompiledAllowlist> globalAllowlist() {
    return globalAllowlist;
  }

  public List<Rule> rules() {
    return compiled.stream().map(CompiledRule::rule).toList();
  }

  /** Metadata of a rule this set contains. */
  public Rule rule(String id) {
    Rule rule = byId.get(id);
    if (rule == null) {
      throw new IllegalArgumentException("unknown rule " + id);
    }
    return rule;
  }
}
