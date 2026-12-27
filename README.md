# Ratchet Java SDK

[![CI](https://github.com/ratchet-relay/ratchet-sdk-java/actions/workflows/ci.yml/badge.svg?branch=main&event=push)](https://github.com/ratchet-relay/ratchet-sdk-java/actions/workflows/ci.yml?query=branch%3Amain+event%3Apush)
[![Ratchet server compatibility](https://github.com/ratchet-relay/ratchet-sdk-java/actions/workflows/server-compatibility.yml/badge.svg)](https://github.com/ratchet-relay/ratchet-sdk-java/actions/workflows/server-compatibility.yml)

The Java client for Ratchet Relay. It speaks the Ratchet wire protocol directly over TLS 1.3. It needs no
native library and has no runtime dependencies.

- Java 17 or later (tested on 17, 21 and 25). A JPMS module, `com.ratchetrelay.client`.
- A blocking API that works well on virtual threads.
- Publish single messages or transactions (begin, commit, prepare, then commit or roll back a prepared
  transaction later). Subscribe with acks and seeks. Administer topics, ACLs and the cluster.
- Spring Boot 4 support: auto-configuration, `@RatchetListener` and `RatchetTemplate`.

The API may still change before 1.0.

## What you need

A running Ratchet Relay Server. The server is not public yet: see [ratchetrelay.com](https://ratchetrelay.com).

The client always uses TLS 1.3 with a client certificate, so it needs three things:

- the address of one or more nodes (`host:port`). Any node can answer, because redirects find the right one;
- a client certificate and its key, as PEM. The key must be unencrypted PKCS#8 (`BEGIN PRIVATE KEY`);
- the CA certificate that signed the servers' certificates.

The server's `rr_certgen` tool makes all three.

The server denies by default. The certificate's identity is its SPIFFE ID (the first `spiffe://` URI SAN),
and ACL rules give that identity rights on topics: `PUBLISH` to send, `CONSUME` to subscribe, `ADMIN` to
create, update and delete topics, `MONITOR` to read health and the node list. The identity named by the
server's `admin_principal` setting may administer until a rule gives someone admin on `*`; use it to add the
first rules (`client.admin().acls()`).

## Maven

```xml
<dependency>
    <groupId>com.ratchetrelay</groupId>
    <artifactId>ratchet-sdk</artifactId>
    <version>0.1.0</version>
</dependency>
```

Gradle: `implementation("com.ratchetrelay:ratchet-sdk:0.1.0")`.

| Artifact | What it is |
|---|---|
| `ratchet-sdk` | The client. |
| `ratchet-spring` | Spring Framework support: listener containers, `RatchetTemplate`, a transaction manager. |
| `ratchet-spring-boot-autoconfigure` | Spring Boot 4 auto-configuration, `ratchet.*` properties, a health indicator. |
| `ratchet-spring-boot-starter` | The one dependency a Spring Boot application adds. |
| `ratchet-test` | `LocalRrd` and `LocalCluster`, which start locally built server binaries for integration tests. |

## Example

```java
import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.TlsConfig;
import com.ratchetrelay.client.messaging.Batch;
import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.Subscription;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

public final class Example {
    public static void main(String[] args) {
        TlsConfig tls = TlsConfig.fromPem(Path.of("client.crt"), Path.of("client.key"), Path.of("ca.crt"));
        try (RatchetClient client = RatchetClient.builder().node("localhost:7443").tls(tls).build()) {
            // The message id is the idempotency key: a resend with the same id is not stored twice.
            client.send("orders", OutgoingMessage.of(MessageId.random(), "hello".getBytes(StandardCharsets.UTF_8)));

            // The server keeps the subscription's position by its name ("billing").
            try (Subscription subscription = client.subscribe("orders", "billing")) {
                Batch batch = subscription.take();
                for (IncomingMessage message : batch.messages()) {
                    System.out.println(message.sequence() + ": "
                            + new String(message.value(), StandardCharsets.UTF_8));
                }
                batch.ack();
            }
        }
    }
}
```

The topic must exist first: `client.admin().topics().create(...)`, or the server's own tools.

A message may carry up to 8 headers: `OutgoingMessage.of(id, value, Map.of("trace-id", bytes))`.
Names are 1 to 32 characters of `[A-Za-z0-9._-]`, compared without case, and none starts with
`rr.`; values are up to 512 bytes. `IncomingMessage.headers()` and `SampledMessage.headers()` give
them back in the order sent, looked up ignoring case. Write names in lower case.

## Spring Boot

```xml
<dependency>
    <groupId>com.ratchetrelay</groupId>
    <artifactId>ratchet-spring-boot-starter</artifactId>
    <version>0.1.0</version>
</dependency>
```

```yaml
ratchet:
  nodes: localhost:7443
  ssl:
    bundle: ratchet
  consumer:                   # optional; unset means the server's default
    batch-max-messages: 500   # 1 to 4096
    batch-max-bytes: 1MB
spring:
  ssl:
    bundle:
      pem:
        ratchet:
          keystore:
            certificate: file:client.crt
            private-key: file:client.key
          truststore:
            certificate: file:ca.crt
```

```java
@Component
class Billing {
    @RatchetListener(topic = "orders", subscription = "billing")
    void onOrder(byte[] value) { ... }

    @RatchetListener(topic = "orders", subscription = "archive", batch = "true",
            batchMaxMessages = "1000", batchMaxBytes = "4MB")
    void onOrders(List<byte[]> values) { ... }
}
```

The `ratchet.consumer` sizes apply to every listener; a listener's own `batchMaxMessages` and
`batchMaxBytes` override them. A message larger than the byte limit comes alone.

To send, inject `RatchetTemplate` and call `send(topic, value)`.

The parameter type picks how a value is read, and the value's type how it is written: `byte[]` as it
is, `String` as UTF-8, a generated Protobuf message class in the Protobuf binary format when
`protobuf-java` is on the class path, and other types as JSON with Jackson 3. A message of a topic
with a Protobuf schema has the content type `application/x-protobuf`, so only a Protobuf message
class (or `byte[]`) can read it.

A listener method may return a `CompletableFuture`: the delivery counts as handled when the future
completes, a failed future goes to the error handler, and the batch is acked when every future has
completed. `delivery-concurrency` (or the annotation's `deliveryConcurrency`) bounds the futures in
flight; the default of 1 keeps sequence order. A stop that outlasts `shutdown-timeout` cancels the
open futures and does not ack, but cancelling a `CompletableFuture` does not stop the work behind it:
make that work safe to repeat, or stop it when the future you returned is cancelled.

With an `ObservationRegistry` bean (for example from Boot's actuator),
`ratchet.template.observation-enabled` and `ratchet.listener.observation-enabled` turn on Micrometer
observations: `ratchet.template` for each send, `ratchet.listener` for each delivery to a single
listener (batch listeners are not observed). The trace context is not carried in message headers
yet, so a send and its delivery are separate traces.

## Building

```sh
./mvnw clean verify -DskipITs
```

The integration tests (`*IT`) start a locally built server, so they need its binaries:
`-Dratchet.server=<path to a server checkout built with CMake>`. Without that path they are skipped.

## License

Apache License 2.0: see [LICENSE](LICENSE) and [NOTICE](NOTICE).

<!-- Second test edit for a throwaway pull request. Do not merge. -->
