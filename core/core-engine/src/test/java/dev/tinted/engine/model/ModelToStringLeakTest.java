package dev.tinted.engine.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.RecordComponent;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Covers model and detection records, so a new record with a text field fails the build. */
class ModelToStringLeakTest {
  private static final String CANARY =
      "CANARY" + HexFormat.of().toHexDigits(new SecureRandom().nextLong());

  /** String components that are metadata by contract and may appear in toString. */
  private static final Set<String> METADATA =
      Set.of(
          "ruleId",
          "category",
          "fingerprint",
          "policyId",
          "id",
          "name",
          "description",
          "regex",
          "keywords",
          "target",
          "regexes",
          "stopwords",
          "source",
          "timestamp");

  @Test
  void noModelRecordPrintsContent() throws Exception {
    List<Class<?>> records = modelRecords();

    assertThat(records)
        .extracting(Class::getSimpleName)
        .contains("GuardInput", "Decision", "Finding", "RawMatch", "Rule", "AuditEvent");
    for (Class<?> type : records) {
      assertThat(newWithCanary(type).toString().contains(CANARY))
          .as("%s.toString() leaks content", type.getSimpleName())
          .isFalse();
    }
  }

  private static List<Class<?>> modelRecords() throws URISyntaxException, IOException {
    Path root =
        Path.of(GuardInput.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    List<Class<?>> records = new ArrayList<>();
    for (String pkg : List.of("model", "detection", "audit")) {
      try (Stream<Path> files = Files.list(root.resolve("dev/tinted/engine/" + pkg))) {
        files
            .map(path -> path.getFileName().toString())
            .filter(name -> name.endsWith(".class") && !name.contains("$"))
            .map(name -> "dev.tinted.engine." + pkg + "." + name.replace(".class", ""))
            .<Class<?>>map(ModelToStringLeakTest::load)
            .filter(Class::isRecord)
            .forEach(records::add);
      }
    }
    return records;
  }

  private static Class<?> load(String name) {
    try {
      return Class.forName(name);
    } catch (ClassNotFoundException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Object newWithCanary(Class<?> type) throws Exception {
    RecordComponent[] components = type.getRecordComponents();
    Class<?>[] types = Stream.of(components).map(RecordComponent::getType).toArray(Class<?>[]::new);
    Object[] values = Stream.of(components).map(ModelToStringLeakTest::valueFor).toArray();
    Constructor<?> constructor = type.getDeclaredConstructor(types);
    return constructor.newInstance(values);
  }

  private static Object valueFor(RecordComponent component) {
    Class<?> type = component.getType();
    if (type == String.class) {
      return METADATA.contains(component.getName()) ? "meta" : CANARY;
    }
    if (type == Optional.class) {
      return Optional.of(CANARY);
    }
    if (type == List.class) {
      boolean holdsText = component.getGenericType().getTypeName().contains("String");
      return holdsText && !METADATA.contains(component.getName()) ? List.of(CANARY) : List.of();
    }
    if (type.isEnum()) {
      return type.getEnumConstants()[0];
    }
    if (type == int.class) {
      return component.getName().equals("end") ? 1 : 0;
    }
    if (type == long.class) {
      return 0L;
    }
    if (type == double.class) {
      return 0.0;
    }
    throw new IllegalStateException("add a value for " + type.getSimpleName());
  }
}
