# Ratchet Java SDK

The Java client for Ratchet Server (`~/projects/ratchet-relay/ratchet-server`). Design notes and the state of the work are outside this repo: see `docs/CLAUDE.md`.

## Working rules

- Never run `git commit` or `git push`. The owner commits. Give one commit message per batch of work.
- Discuss before building. A new public class, method or package, or a change to `api.md`, is agreed with the owner first. Take the agreed option for anything already decided.
- Work in small slices that fit one session.

## Code rules

- Java 17 language level (`maven.compiler.release` 17). Tests run on Java 17, 21 and 25.
- Never use `var`. Write every type.
- Services are interfaces; values are final classes, not records. The one exception: builders are nested final classes.
- No runtime dependencies. Log with `System.Logger`. Tests use JUnit 5.
- Unchecked exceptions only, all under `RatchetException`, each with `isRetryable()`.
- `byte[]` values are kept as given, never copied.
- Blocking API. Do not hold `synchronized` during network I/O (it pins virtual threads before Java 24): use `ReentrantLock`.
- The wire format is in the server's `include/ratchet/net/protocol.h`: little endian, CRC32C, frame version 1. Keep every frame codec in `com.ratchetrelay.client.internal.protocol`, so a protocol change touches one package.
- Nothing in `internal` is exported from `module-info.java`.
