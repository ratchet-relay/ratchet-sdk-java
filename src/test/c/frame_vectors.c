/*
 * Writes frame test vectors made by the server's own C codecs, so the Java codec is tested against
 * the reference and not only against itself. Build and run with gen-frame-vectors.sh.
 *
 * Output, one vector per line ('#' starts a comment):
 *   frame NAME HEX               a whole frame (header and body) from the C encoders
 *   header VERDICT HEX           16 header bytes and what rr_net_frame_header_decode says: ok or corrupt
 */
#include <inttypes.h>
#include <stdio.h>
#include <string.h>

#include "ratchet/core/endian.h"
#include "ratchet/net/client_frame.h"
#include "ratchet/net/frame.h"

static void hex(const uint8_t *p, size_t n)
{
	for (size_t i = 0; i < n; i++) {
		printf("%02x", p[i]);
	}
}

static void frame(const char *name, uint8_t type, const uint8_t *body, size_t len)
{
	static uint8_t out[RR_NET_FRAME_HEADER_BYTES + 4096];
	size_t n = rr_net_client_frame_build(out, type, body, len);

	printf("frame %s ", name);
	hex(out, n);
	printf("\n");
}

static void header(uint8_t version, uint8_t type, uint16_t reserved, uint32_t group, uint32_t len)
{
	uint8_t h[RR_NET_FRAME_HEADER_BYTES];
	rr_net_frame_header_t fh;

	h[0] = version;
	h[1] = type;
	rr_put_le16(h + 2, reserved);
	rr_put_le32(h + 4, group);
	rr_put_le32(h + 8, len);
	rr_put_le32(h + 12, 0xA1B2C3D4u);

	printf("header %s ", rr_net_frame_header_decode(h, &fh) == RR_OK ? "ok" : "corrupt");
	hex(h, sizeof(h));
	printf("\n");
}

int main(void)
{
	uint8_t body[4096];

	printf("# Made by src/test/c/frame_vectors.c from the server's C codecs. Do not edit.\n");

	rr_net_client_hello_t ch = {RR_NET_CLIENT_VERSION, 0};
	rr_net_client_hello_encode(&ch, body);
	frame("client_hello", RR_NET_FRAME_CLIENT_HELLO, body, RR_NET_CLIENT_HELLO_BYTES);

	/* client_hello_caps: version 1, capabilities 0x01020304 */
	rr_net_client_hello_t ch2 = {RR_NET_CLIENT_VERSION, 0x01020304u};
	rr_net_client_hello_encode(&ch2, body);
	frame("client_hello_caps", RR_NET_FRAME_CLIENT_HELLO, body, RR_NET_CLIENT_HELLO_BYTES);

	/* server_hello: every field a distinct value, the high bit set where a field allows it. */
	rr_net_server_hello_t sh = {
	    .version = RR_NET_CLIENT_VERSION,
	    .caps = 0x80000001u,
	    .session_id = 0xF1E2D3C4B5A69788ull,
	    .max_message_bytes = 1048576u,
	    .max_frame_bytes = 8454144u,
	    .txn_max_bytes = 0xFFFFFFFFu,
	    .txn_max_messages = 10000u,
	    .txn_timeout_ms = 30000u,
	};
	rr_net_server_hello_encode(&sh, body);
	frame("server_hello", RR_NET_FRAME_SERVER_HELLO, body, RR_NET_SERVER_HELLO_BYTES);

	/* error: request id 0xDEADBEEF, code BUSY */
	rr_net_error_t e = {0xDEADBEEFu, RR_NET_ERR_BUSY};
	rr_net_error_encode(&e, body);
	frame("error_busy", RR_NET_FRAME_ERROR, body, RR_NET_ERROR_BYTES);

	/* error_unknown: request id 7, a code the client does not know (999) */
	rr_net_error_t e2 = {7u, 999u};
	rr_net_error_encode(&e2, body);
	frame("error_unknown", RR_NET_FRAME_ERROR, body, RR_NET_ERROR_BYTES);

	/* ping and pong: token 0x8877665544332211 */
	rr_net_ping_encode(0x8877665544332211ull, body);
	frame("ping", RR_NET_FRAME_PING, body, RR_NET_PING_BYTES);
	frame("pong", RR_NET_FRAME_PONG, body, RR_NET_PING_BYTES);

	/* empty: a frame with no body (the CRC covers the header alone) */
	frame("empty", RR_NET_FRAME_FOUND_OK, body, 0);

	/* long: 1000 body bytes i * 7 + 3, to test the CRC over a longer body */
	for (size_t i = 0; i < 1000; i++) {
		body[i] = (uint8_t) (i * 7u + 3u);
	}
	frame("long", RR_NET_FRAME_PUBLISH, body, 1000);

	/* Headers: what the C decoder accepts and refuses. */
	header(1, RR_NET_FRAME_SERVER_HELLO, 0, 0, 36);
	header(1, RR_NET_FRAME_CLIENT_HELLO, 0, 0, 0);
	header(1, RR_NET_FRAME_SETTING_OK, 0, 0, 5);
	header(1, RR_NET_FRAME_PING, 0, 0, RR_NET_CLIENT_BODY_MAX);
	header(1, RR_NET_FRAME_PING, 0, 0, RR_NET_CLIENT_BODY_MAX + 1u);
	header(1, RR_NET_FRAME_PING, 0, 0, 0xFFFFFFFFu);
	header(0, RR_NET_FRAME_PING, 0, 0, 8);
	header(2, RR_NET_FRAME_PING, 0, 0, 8);
	header(1, RR_NET_FRAME_PING, 1, 0, 8);
	header(1, RR_NET_FRAME_PING, 0x100, 0, 8);
	header(1, RR_NET_FRAME_PING, 0, 1, 8);
	header(1, RR_NET_FRAME_SERVER_HELLO, 0, 0x80000000u, 36);
	header(1, 0, 0, 0, 0);
	header(1, 9, 0, 0, 0);
	header(1, 15, 0, 0, 0);
	header(1, 73, 0, 0, 0);
	header(1, 255, 0, 0, 0);
	/* 23 is retired, but the C decoder still takes it: it checks the range only. */
	header(1, 23, 0, 0, 0);
	/* Node frames: the C decoder takes them, a client refuses them. */
	header(1, RR_NET_FRAME_HELLO, 0, 0, 8);
	header(1, RR_NET_FRAME_CONSENSUS, 0, 5, 100);

	return 0;
}
