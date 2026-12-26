# Contributing

Contributions are welcome through pull requests to `main`. Nobody pushes to `main` directly.

## License of contributions

The Java SDK is licensed under the Apache License, version 2.0 (`LICENSE`). There is no separate
agreement to sign: as section 5 of that license says, what you submit is licensed under it too.
You keep the copyright in your work.

## Issues

Report a bug or a feature request through the issue forms. Report a security problem privately,
through
[the security report form](https://github.com/ratchet-relay/ratchet-sdk-java/security/advisories/new),
never in a public issue.

## Checks

Every push to a pull request runs the unit tests and checks that the SDK follows the server's
client changes. When you merge, the merge queue runs every test, the integration tests included,
against a server built from the commit in `.github/ratchet-server.ref`, before `main` moves; a
failure there is reported on the pull request.

## Before you open a pull request

- Discuss a new public class, method or package in an issue first. A change to the wire protocol
  starts in [ratchet-server](https://github.com/ratchet-relay/ratchet-server).
- Follow the code rules in `CLAUDE.md` ("Code rules"). The SDK targets Java 17; build on JDK 21
  or later so that `verify` runs Spotless and Checkstyle. `./mvnw spotless:apply` fixes the
  format; the blank-line rules are checked by Checkstyle and are not fixed for you.
- Build: `./mvnw clean verify -DskipITs`. The integration tests (`*IT`) need a server built with
  CMake: `-Dratchet.server=<path to a ratchet-server checkout>`.
- Keep `ratchet-sdk` free of runtime dependencies.
- Add tests for what you change.
- Keep a pull request to one change.

<!-- Test edit for a throwaway pull request. Do not merge. -->
