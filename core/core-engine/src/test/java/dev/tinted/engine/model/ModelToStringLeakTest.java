package dev.tinted.engine.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Constructor;
import java.lang.reflect.RecordComponent;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Covers every record in the package, so a new record with a text field fails the build. */
class ModelToStringLeakTest {
  private static final String CANARY =
      "CANARY" + HexFormat.of().toHexDigits(new SecureRandom().nextLong());

  /** String components that are metadata by contract and may appear in toString. */
  private static final Set<String> METADATA =
      Set.of("ruleId", "category", "fingerprint", "policyId");

  @Test
  void noModelRecordPrintsContent() throws Exception {
    List<Class<?>> records = modelRecords();

    assertThat(records)
        .extracting(Class::getSimpleName)
        .contains("GuardInput", "Decision", "Finding");
    for (Class<?> type : records) {
      assertThat(newWithCanary(type).toString().contains(CANARY))
          .as("%s.toString() leaks content", type.getSimpleName())
          .isFalse();
    }
  }

  private static List<Class<?>> modelRecords() throws URISyntaxException, Exception {
    Path root =
        Path.of(GuardInput.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    try (Stream<Path> files = Files.list(root.resolve("dev/tinted/engine/model"))) {
      return files
          .map(path -> path.getFileName().toString())
          .filter(name -> name.endsWith(".class"))
          .map(name -> "dev.tinted.engine.model." + name.replace(".class", ""))
          .<Class<?>>map(ModelToStringLeakTest::load)
          .filter(Class::isRecord)
          .toList();
    }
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
      return List.of();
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
    throw new IllegalStateException("add a value for " + type.getSimpleName());
  }
}
