## What changed

<!-- What the change does and why. Name the issue it resolves, as "Fixes" followed by its number. -->

## How it was tested

<!-- The tests added or run, the Java versions, and whether the integration tests ran against a server. -->

## Checklist

- [ ] Tests cover the change, including its failure cases.
- [ ] `./mvnw verify` passes on JDK 21 or later, so Spotless and Checkstyle ran.
- [ ] `ratchet-sdk` still has no runtime dependencies, and nothing in `internal` is exported.
- [ ] A protocol change follows the server's `CLIENT-CHANGES.md` and carries its `@ClientProtocol<N>` tests.
- [ ] A new public class, method or package was agreed in an issue first.
