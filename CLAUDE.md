# Ratchet Java SDK

The Java client for Ratchet Server (`~/projects/ratchet-relay/ratchet-server`). Design notes and the state of the work are outside this repo: see `docs/CLAUDE.md`.

## Layout

A Maven multi-module build. The root `pom.xml` is `ratchet-parent` (plugin versions, Java release, shared rules). Modules:

- `ratchet-sdk/`: the SDK (artifactId `ratchet-sdk`, JPMS module `com.ratchetrelay.client`). Paths in the rules below (`src/...`, `spec/...`) are inside it.
- `ratchet-spring/` (Spring library; Spring Framework only, no Boot), `ratchet-spring-boot-autoconfigure/` (only auto-configuration, properties, health) and `ratchet-spring-boot-starter/` (no code). Built against Spring Boot 4.2 (its BOM is imported in the Spring modules only); the `boot-4.1` profile (`mvn -Pboot-4.1 clean verify`) tests them against the latest 4.1.x. Design and state: `spring.md` next to the SDK notes.
- `ratchet-test/` (published: `LocalRrd`, `LocalCluster`) and `ratchet-e2e/` (every `*IT`, never published).
- `ratchet-build-tools/`: the coding standard's Checkstyle checks. A standalone POM (no parent, version `1`), built only in the `style` profile (JDK 21 and later), never published.

## Working rules

- Never run `git commit` or `git push`. The owner commits. Give one commit message per batch of work.
- One branch and one pull request per batch, squash-merged through the merge queue: the commit on `main` has a new hash. A formatting-only commit goes into `.git-blame-ignore-revs` by its hash on `main`, in a later pull request.
- Discuss before building. A new public class, method or package, or a change to `api.md`, is agreed with the owner first. Take the agreed option for anything already decided.
- Work in small slices that fit one session.

## Code rules

- Java 17 language level (`maven.compiler.release` 17). Tests run on Java 17, 21 and 25.
- Never use `var`. Write every type.
- Format: google-java-format, AOSP style (4-space indents, +8 continuation, 100 columns; Javadoc is not reformatted). Run `./mvnw spotless:apply` on JDK 21 or later.
- A comment hugs its code: no blank line after a comment that stands on its own lines.
- Control structures (`if`, `switch`, `for`, `while`, `do`, `try`, `synchronized`) have a blank line before and after, except at the start or end of a block. An `if`/`else` chain, `try`/`catch`/`finally` and `do`/`while` are one structure each; the blank line goes above the comments of a structure.
- The `style` profile (on with JDK 21 and later) checks all of this in `verify`: Spotless, and the Checkstyle checks of `ratchet-build-tools`. A JDK 17 build skips the checks.
- Services are interfaces; values are final classes, not records. The one exception: builders are nested final classes.
- `ratchet-sdk` has no runtime dependencies (an enforcer rule in its POM). The Spring modules depend on Spring and log through Spring's `LogAccessor`. Log with `System.Logger`. Tests use JUnit 5.
- Unchecked exceptions only, all under `RatchetException`, each with `isRetryable()`.
- `byte[]` values are kept as given, never copied.
- Blocking API. Do not hold `synchronized` during network I/O (it pins virtual threads before Java 24): use `ReentrantLock`.
- The wire format is in the server's `include/ratchet/net/protocol.h`: little endian, CRC32C, frame version 1. Keep every frame codec in `com.ratchetrelay.client.internal.protocol`, so a protocol change touches one package.
- Nothing in `internal` is exported from `module-info.java`.

## Protocol versions

- The wire has two versions: the frame version (byte 0 of every header, `Protocol.FRAME_VERSION`) and the client protocol version (sent in `CLIENT_HELLO`, `Protocol.CLIENT_VERSION`). These rules are about the client protocol version, which is per connection.
- Decoders are strict: they accept only defined bits and values, and refuse the rest as corrupt, as the server's C decoders do.
- Before 0.1, changes go into version 1 in place: a break is fine, and the SDK takes a new bit when it moves `.github/ratchet-server.ref`.
- After 0.1, a change comes with a new client protocol version. The server sends only what the version negotiated on the connection defines, and keeps older versions until their LTS ends. The SDK speaks every version it supports and negotiates down to the server's. That needs the server's hello to choose a version, which it does not do yet (it refuses any version but its own): until it does, the SDK offers and accepts only `Protocol.CLIENT_VERSION`.
- The codec tests (`*FramesTest`) and `frame-vectors.txt` test the newest version.
- On a bump from N to N+1, before changing the codecs: list the frames that change, copy their version N tests into `ClientProtocol<N>Test` (one class per version, in `com.ratchetrelay.client.internal.protocol`), and their version N vectors into a vector file for N. A frame that does not change is tested once, by the codec tests.
- Every protocol test class (the codec tests, each `ClientProtocol<N>Test`, and a FakeServer test whose subject is a version's frame or bit) carries its version's annotation, `@ClientProtocol<N>`. The annotation adds `@Tag("protocol-N")`, so one version can run alone, and an extension that logs a failure as `client protocol N: <test> failed: <cause>`.
- Behavior tests (routing, redirects, retries, timeouts, value classes) and the ITs carry no version and must not depend on one. They build and read frames only through the codec classes, never by raw bytes or offsets.
- A behavior test that checks what the SDK sent reads the request through its codec: each request codec has a `decodeRequest` (or a field reader) that tests use to play a server.
- Retiring version N is one pull request: raise `Protocol.CLIENT_VERSION_OLDEST`, and delete `@ClientProtocol<N>`, `ClientProtocol<N>Test`, its vector file and its code path. `ClientProtocolTestsTest` fails the build when a `ClientProtocol<N>` annotation or test is outside `CLIENT_VERSION_OLDEST` to `CLIENT_VERSION`, or when a codec test (`*FramesTest`, `FrameCodecTest`) carries no version.
