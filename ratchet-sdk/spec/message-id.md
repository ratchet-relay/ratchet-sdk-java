# Stable message ids: `MessageId.fromParts(String... parts)`

The server uses the 16-byte message id as its idempotency key: it does not store a message whose id it already has. `MessageId.from` makes the id from the parts that identify a message in the application, so a process that starts again sends the same id for the same event. Every Ratchet SDK must give the same id for the same parts. This page is the specification.

## Algorithm (version 1)

1. There is at least one part. No part, or a null part, is an argument error. An empty part is allowed.
2. The input is the UTF-8 bytes of the tag `ratchet.message-id.v1`, then, for each part in order:
   - its UTF-8 byte length as a 4-byte little-endian unsigned integer,
   - its UTF-8 bytes.

   The length keeps `("ab", "c")` and `("a", "bc")` apart.
3. The hash is the SHA-256 of the input. (SHA-1, and so UUID version 5, is not used.)
4. The id is the first 16 bytes of the hash, made a UUID version 8 (RFC 9562):
   - byte 6 = (byte 6 & 0x0F) | 0x80
   - byte 8 = (byte 8 & 0x3F) | 0x80

   The version bits make an all-zero id impossible.

Text is not normalized. The same text in another Unicode normal form gives another id (see the `café` vectors below). Normalize in the application if the source of the text can vary.

## Test vectors

The id is in UUID text form. Parts are shown as JSON strings. The same vectors, in a form for tests, are in `src/test/resources/com/ratchetrelay/client/messaging/message-id-vectors.txt`. They were made by an implementation separate from the Java SDK.

| Parts | Id |
|---|---|
| `["order-1234"]` | `3cca6d6f-a614-8975-9972-76c8a4f45345` |
| `["order", "1234", "created"]` | `f02e5d1b-fb95-8ffe-bce2-2ae0a2f2151a` |
| `["ab", "c"]` | `94b9936a-36b3-8b27-b978-ac7ca60eb684` |
| `["a", "bc"]` | `926e8575-fe40-8a78-9875-5739a1c59248` |
| `[""]` | `641c94d3-c05b-84ff-8ef5-b0fd5eb03148` |
| `["", ""]` | `f0713ea2-6a8f-8b5a-9309-10872c635d7f` |
| `["café"]` (`café`, NFC) | `a43d257e-7abc-8d15-ace0-a58a2f4455a2` |
| `["café"]` (`café`, NFD) | `ca189930-f1e4-8cbb-a6cc-49bc1dd27456` |
| `["日本", "😀"]` (`日本`, 😀) | `8d0531ff-bc36-829a-b5ab-9f0fcdf0918c` |
| `["x" repeated 300 times]` | `eaa8bdd3-f404-8b52-aaa2-74e78d76302e` |
