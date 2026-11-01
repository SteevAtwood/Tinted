package dev.tinted.engine.policy;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Severity;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/** Parses and validates policy JSON, reporting every problem with its path and never a value. */
public final class PolicyLoader {
  /** Above this a clipboard check could not finish inside the daemon's time budget. */
  private static final int MAX_INPUT_BYTES_LIMIT = 16 * 1024 * 1024;

  private static final String BUNDLED_RESOURCE = "/dev/tinted/engine/policies/default.json";
  private static final Pattern POLICY_ID = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,63}$");
  private static final Pattern FINGERPRINT = Pattern.compile("^[0-9a-f]{16}$");
  private static final Set<String> TOP_KEYS =
      Set.of("id", "version", "defaultAction", "maxInputBytes", "rules", "allowlist");
  private static final Set<String> RULE_KEYS = Set.of("match", "action");
  private static final Set<String> MATCH_KEYS = Set.of("severity", "category", "ruleId");
  private static final Set<String> ALLOWLIST_KEYS = Set.of("fingerprints", "regexes", "ruleIds");

  private static final JsonMapper MAPPER =
      JsonMapper.builder()
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
          .build();

  private final List<PolicyError> errors = new ArrayList<>();

  private PolicyLoader() {}

  /** The policy shipped with the engine. */
  public static Policy bundled() {
    try (InputStream in = PolicyLoader.class.getResourceAsStream(BUNDLED_RESOURCE)) {
      if (in == null) {
        throw new PolicyException(List.of(new PolicyError("", "bundled policy is missing")));
      }
      return load(in);
    } catch (IOException e) {
      throw new PolicyException(List.of(new PolicyError("", "bundled policy cannot be read")));
    }
  }

  /**
   * Loads a policy.
   *
   * @throws PolicyException listing every problem found
   */
  public static Policy load(InputStream json) {
    JsonNode root;
    try {
      root = MAPPER.readTree(json);
    } catch (JacksonException e) {
      JsonLocation location = e.getLocation();
      String where =
          location == null
              ? "not valid JSON"
              : "not valid JSON at line "
                  + location.getLineNr()
                  + ", column "
                  + location.getColumnNr();
      throw new PolicyException(List.of(new PolicyError("", where)));
    } catch (IOException e) {
      throw new PolicyException(List.of(new PolicyError("", "cannot be read")));
    }
    return new PolicyLoader().parse(root);
  }

  private Policy parse(JsonNode root) {
    if (root == null || !root.isObject()) {
      throw new PolicyException(List.of(new PolicyError("", "must be a JSON object")));
    }
    checkKeys(root, "", TOP_KEYS);

    String id = null;
    JsonNode idNode = required(root, "", "id");
    if (idNode != null) {
      if (idNode.isTextual() && POLICY_ID.matches(idNode.textValue())) {
        id = idNode.textValue();
      } else {
        error("/id", "must be a lowercase id of at most 64 letters, digits, - or _");
      }
    }
    JsonNode version = required(root, "", "version");
    if (version != null && !(version.isInt() && version.intValue() == 1)) {
      error("/version", "must be 1");
    }
    Action defaultAction = action(required(root, "", "defaultAction"), "/defaultAction");
    int maxInputBytes = maxInputBytes(required(root, "", "maxInputBytes"));
    List<PolicyRule> rules = rules(required(root, "", "rules"));

    Set<String> fingerprints = new HashSet<>();
    List<Pattern> regexes = new ArrayList<>();
    Set<String> ruleIds = new HashSet<>();
    JsonNode allowlist = root.get("allowlist");
    if (allowlist != null) {
      if (allowlist.isObject()) {
        checkKeys(allowlist, "/allowlist", ALLOWLIST_KEYS);
        fingerprints = fingerprints(allowlist.get("fingerprints"));
        regexes = regexes(allowlist.get("regexes"));
        ruleIds = strings(allowlist.get("ruleIds"), "/allowlist/ruleIds");
      } else {
        error("/allowlist", "must be an object");
      }
    }

    if (!errors.isEmpty()) {
      throw new PolicyException(errors);
    }
    return new Policy(id, defaultAction, maxInputBytes, rules, fingerprints, regexes, ruleIds);
  }

  private int maxInputBytes(JsonNode node) {
    if (node == null) {
      return 0;
    }
    if (!node.isInt() || node.intValue() < 1 || node.intValue() > MAX_INPUT_BYTES_LIMIT) {
      error("/maxInputBytes", "must be a whole number from 1 to " + MAX_INPUT_BYTES_LIMIT);
      return 0;
    }
    return node.intValue();
  }

  private List<PolicyRule> rules(JsonNode node) {
    List<PolicyRule> rules = new ArrayList<>();
    if (node == null) {
      return rules;
    }
    if (!node.isArray()) {
      error("/rules", "must be an array");
      return rules;
    }
    int index = 0;
    for (JsonNode rule : node) {
      PolicyRule parsed = rule(rule, "/rules/" + index);
      if (parsed != null) {
        rules.add(parsed);
      }
      index++;
    }
    return rules;
  }

  private PolicyRule rule(JsonNode node, String path) {
    if (!node.isObject()) {
      error(path, "must be an object");
      return null;
    }
    checkKeys(node, path, RULE_KEYS);
    Action action = action(required(node, path, "action"), path + "/action");
    JsonNode match = required(node, path, "match");
    if (match == null) {
      return null;
    }
    if (!match.isObject()) {
      error(path + "/match", "must be an object");
      return null;
    }
    checkKeys(match, path + "/match", MATCH_KEYS);
    Set<Severity> severities = severities(match.get("severity"), path + "/match/severity");
    Set<String> categories = matchStrings(match.get("category"), path + "/match/category");
    Set<String> ruleIds = matchStrings(match.get("ruleId"), path + "/match/ruleId");
    if (severities.isEmpty() && categories.isEmpty() && ruleIds.isEmpty()) {
      error(path + "/match", "must set severity, category, or ruleId");
      return null;
    }
    return action == null ? null : new PolicyRule(severities, categories, ruleIds, action);
  }

  /** An empty array would widen the rule by removing its condition, so it is an error. */
  private Set<String> matchStrings(JsonNode node, String path) {
    if (node != null && node.isArray() && node.isEmpty()) {
      error(path, "must be a non-empty array");
      return Set.of();
    }
    return strings(node, path);
  }

  private Set<Severity> severities(JsonNode node, String path) {
    Set<Severity> severities = new HashSet<>();
    if (node == null) {
      return severities;
    }
    if (!node.isArray() || node.isEmpty()) {
      error(path, "must be a non-empty array");
      return severities;
    }
    int index = 0;
    for (JsonNode value : node) {
      try {
        severities.add(Severity.valueOf(value.asText()));
      } catch (IllegalArgumentException e) {
        error(path + "/" + index, "must be LOW, MEDIUM, HIGH, or CRITICAL");
      }
      index++;
    }
    return severities;
  }

  private Action action(JsonNode node, String path) {
    if (node == null) {
      return null;
    }
    try {
      if (node.isTextual()) {
        return Action.valueOf(node.textValue());
      }
    } catch (IllegalArgumentException e) {
      // Reported below, with the same text as a wrong type.
    }
    error(path, "must be ALLOW, WARN, REDACT, or BLOCK");
    return null;
  }

  private Set<String> fingerprints(JsonNode node) {
    String path = "/allowlist/fingerprints";
    Set<String> values = new HashSet<>();
    if (node == null) {
      return values;
    }
    if (!node.isArray()) {
      error(path, "must be an array");
      return values;
    }
    int index = 0;
    for (JsonNode value : node) {
      if (value.isTextual() && FINGERPRINT.matches(value.textValue())) {
        values.add(value.textValue());
      } else {
        error(path + "/" + index, "must be 16 lowercase hex characters");
      }
      index++;
    }
    return values;
  }

  private List<Pattern> regexes(JsonNode node) {
    String path = "/allowlist/regexes";
    List<Pattern> values = new ArrayList<>();
    if (node == null) {
      return values;
    }
    if (!node.isArray()) {
      error(path, "must be an array");
      return values;
    }
    int index = 0;
    for (JsonNode value : node) {
      if (!value.isTextual()) {
        error(path + "/" + index, "must be a string");
      } else {
        try {
          Pattern pattern = Pattern.compile(value.textValue());
          if (pattern.matcher("").find()) {
            error(path + "/" + index, "matches empty text, so it would allowlist every secret");
          } else {
            values.add(pattern);
          }
        } catch (PatternSyntaxException e) {
          error(path + "/" + index, "is not a regex RE2/J can compile");
        }
      }
      index++;
    }
    return values;
  }

  private Set<String> strings(JsonNode node, String path) {
    Set<String> values = new HashSet<>();
    if (node == null) {
      return values;
    }
    if (!node.isArray()) {
      error(path, "must be an array");
      return values;
    }
    int index = 0;
    for (JsonNode value : node) {
      if (value.isTextual() && !value.textValue().isBlank()) {
        values.add(value.textValue());
      } else {
        error(path + "/" + index, "must be a non-empty string");
      }
      index++;
    }
    return values;
  }

  private JsonNode required(JsonNode node, String path, String key) {
    JsonNode value = node.get(key);
    if (value == null || value.isNull()) {
      error(path + "/" + key, "is required");
      return null;
    }
    return value;
  }

  /** Unknown key names are not echoed: a typo could be pasted content. */
  private void checkKeys(JsonNode node, String path, Set<String> known) {
    Iterator<String> names = node.fieldNames();
    while (names.hasNext()) {
      if (!known.contains(names.next())) {
        error(path.isEmpty() ? "/" : path, "has an unknown key, allowed: " + sorted(known));
      }
    }
  }

  private static String sorted(Set<String> values) {
    return String.join(", ", values.stream().sorted().toList());
  }

  private void error(String path, String problem) {
    errors.add(new PolicyError(path, problem));
  }
}
