# Maven build for the Tinted core

`core/pom.xml` is the parent (`<packaging>pom</packaging>`) with modules `core-engine`, `core-daemon`, `core-cli`, and `core-bench`. Every check runs through `cd core && mvn -B verify` locally and in `.github/workflows/core.yml` (ubuntu and macOS runners).

## Parent pom essentials

```xml
<properties>
  <maven.compiler.release>21</maven.compiler.release>
  <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  <project.build.outputTimestamp>2026-01-01T00:00:00Z</project.build.outputTimestamp>
  <!-- one property per library, exact versions only -->
  <re2j.version>...</re2j.version>
  <jackson.version>...</jackson.version>
</properties>
```

- `maven.compiler.release` 21 compiles against the Java 21 API even on a newer JDK.
- `project.build.outputTimestamp` makes jar entries reproducible.
- Put every dependency version in `<dependencyManagement>` and every plugin version in `<pluginManagement>`. Child modules declare dependencies without versions.
- Pin exact versions. No ranges, no `LATEST`, no `RELEASE`, no SNAPSHOT dependencies. Look up the current release when adding one; do not copy a version from memory.
- Prefer a BOM (`jackson-bom`, `junit-bom`) imported in `dependencyManagement` with `<scope>import</scope>` when the library publishes one.

## Module dependencies

| Module | Depends on | Output |
|---|---|---|
| `core-engine` | RE2/J, Jackson | plain jar, no I/O beyond reading policy and rules |
| `core-daemon` | `core-engine`, Jackson | runnable fat jar |
| `core-cli` | `core-engine`, Jackson | runnable fat jar `core-cli.jar` |
| `core-bench` | `core-engine`, `core-daemon`, JMH | `benchmarks.jar` |

Keep `core-engine` free of HTTP, CLI, and process code. If a new dependency appears there, question it.

## Enforcer

Bind `maven-enforcer-plugin` in the parent:

- `requireJavaVersion` with `[21,)` and `requireMavenVersion` with the minimum supported Maven (3.9).
- `dependencyConvergence` so transitive versions do not drift.
- `bannedDependencies` excluding `org.projectlombok:*`, `org.springframework:*`, and `org.springframework.boot:*`.
- `requirePluginVersions` so no plugin floats.

Enforcer cannot see code-level bans. The rule "RE2/J only, no `java.util.regex` for rules" is enforced by a source-scanning test in `core-engine` (see [testing.md](testing.md)). If the repo uses Checkstyle, also add `IllegalImport` with `illegalPkgs` set to `java.util.regex` for the engine packages. Neither Checkstyle nor the text scan catches `String.split`, `matches`, or `replaceAll`; those stay a review item.

## Formatting and lint

Phase 0 picks one: Spotless with google-java-format, or Checkstyle. Bind the check goal (`spotless:check` or `checkstyle:check`) to the `verify` phase so CI fails on drift. Apply fixes with `mvn spotless:apply`; never reformat unrelated files in a feature change.

## Tests

- `maven-surefire-plugin` 3.x runs JUnit 5 without extra providers. Configure system properties such as `tinted.fixtures` there.
- If daemon HTTP tests become slow, move them to `*IT.java` under `maven-failsafe-plugin` so `mvn test` stays fast and `mvn verify` still runs them. Follow whatever the repo already does.

## Runnable jars

Use `maven-shade-plugin` in `core-cli` and `core-daemon`:

```xml
<build>
  <finalName>core-cli</finalName>
  <plugins>
    <plugin>
      <artifactId>maven-shade-plugin</artifactId>
      <executions><execution><phase>package</phase><goals><goal>shade</goal></goals>
        <configuration>
          <createDependencyReducedPom>false</createDependencyReducedPom>
          <transformers>
            <transformer implementation="org.apache.maven.plugins.shade.resource.ManifestResourceTransformer">
              <mainClass>dev.tinted.cli.Main</mainClass>
            </transformer>
            <transformer implementation="org.apache.maven.plugins.shade.resource.ServicesResourceTransformer"/>
          </transformers>
          <filters><filter><artifact>*:*</artifact><excludes>
            <exclude>META-INF/*.SF</exclude><exclude>META-INF/*.DSA</exclude><exclude>META-INF/*.RSA</exclude>
            <exclude>module-info.class</exclude><exclude>META-INF/versions/*/module-info.class</exclude>
          </excludes></filter></filters>
        </configuration></execution></executions>
    </plugin>
  </plugins>
</build>
```

`finalName` gives the paths used in `CLAUDE.md` (`core/core-cli/target/core-cli.jar`). Phase 7 runs `jdeps --print-module-deps` on the daemon jar to choose `jlink` modules, so keep the daemon jar self-contained.

## JMH module

- Add `jmh-core` as a dependency and register `jmh-generator-annprocess` in `maven-compiler-plugin` `<annotationProcessorPaths>`. Newer JDKs no longer run annotation processors found on the classpath by default, so the explicit path keeps the build working across JDK upgrades.
- Shade to `benchmarks.jar` with `org.openjdk.jmh.Main` as the main class.
- `mvn verify` builds the benchmarks but does not run them.

## Commands

```bash
cd core && mvn -B verify                       # build, format check, all tests
cd core && mvn -B -pl core-cli -am package     # CLI jar only
cd core && mvn -B -pl core-bench -am package   # benchmarks.jar
```

Use `-ntp` in CI to keep logs short.
