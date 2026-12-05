/*
 * Writes frame test vectors made by the server's own C codecs, so the Java codec is tested against
 * the reference and not only against itself. Build and run with gen-frame-vectors.sh.
 *
 * Output, one vector per line ('#' starts a comment):
 *   frame NAME HEX               a whole frame (header and body) from the C encoders
 *   header VERDICT HEX           16 header bytes and what rr_net_frame_header_decode says: ok or corrupt
 */
#include <inttypes.h>
#include <stdbool.h>
#include <stdio.h>
#include <string.h>

#include "ratchet/core/endian.h"
#include "ratchet/format/acl.h"
#include "ratchet/format/record.h"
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

	/* Slice 2: requests the Java encoders must match byte for byte, and replies they must decode. */
	size_t n = 0;

	/* redirect: request id 0x01020304, term 0x1122334455667788, leader node2.example.org:7444 */
	rr_net_redirect_t rd = {.request_id = 0x01020304u, .term = 0x1122334455667788ull, .port = 7444};
	snprintf(rd.host, sizeof(rd.host), "%s", "node2.example.org");
	rr_net_redirect_encode(&rd, body, &n);
	frame("redirect", RR_NET_FRAME_REDIRECT, body, n);

	/* topic_create_full: request 7, every field set, group "orders", extensions rr_protobuf, audit */
	rr_net_topic_create_t tc;
	memset(&tc, 0, sizeof(tc));
	tc.request_id = 7u;
	tc.partition_count = 3u;
	tc.segment_bytes = 67108864ull;
	tc.max_message_bytes = 1048576ull;
	tc.retention_ms = 604800000ull;
	tc.encryption = RR_NET_ENC_ON;
	snprintf(tc.name, sizeof(tc.name), "%s", "orders.v1");
	snprintf(tc.group, sizeof(tc.group), "%s", "orders");
	tc.exts.count = 2;
	snprintf(tc.exts.name[0], sizeof(tc.exts.name[0]), "%s", "rr_protobuf");
	snprintf(tc.exts.name[1], sizeof(tc.exts.name[1]), "%s", "audit");
	rr_net_topic_create_encode(&tc, body, &n);
	frame("topic_create_full", RR_NET_FRAME_TOPIC_CREATE, body, n);

	/* topic_create_new_group: request 8, name t, new group g1, retention for ever, encryption off */
	memset(&tc, 0, sizeof(tc));
	tc.request_id = 8u;
	tc.retention_ms = UINT64_MAX;
	tc.encryption = RR_NET_ENC_OFF;
	tc.new_group = true;
	snprintf(tc.name, sizeof(tc.name), "%s", "t");
	snprintf(tc.group, sizeof(tc.group), "%s", "g1");
	rr_net_topic_create_encode(&tc, body, &n);
	frame("topic_create_new_group", RR_NET_FRAME_TOPIC_CREATE, body, n);

	/* topic_create_defaults: request 9, name t, everything else zero */
	memset(&tc, 0, sizeof(tc));
	tc.request_id = 9u;
	snprintf(tc.name, sizeof(tc.name), "%s", "t");
	rr_net_topic_create_encode(&tc, body, &n);
	frame("topic_create_defaults", RR_NET_FRAME_TOPIC_CREATE, body, n);

	/* topic_create_ok: request 7, topic id 0x80000001, log index 42 */
	rr_net_topic_create_ok_t tco = {7u, 0x80000001u, 42ull};
	rr_net_topic_create_ok_encode(&tco, body);
	frame("topic_create_ok", RR_NET_FRAME_TOPIC_CREATE_OK, body, RR_NET_TOPIC_CREATE_OK_BYTES);

	/* topic_list: request 10, index 2, pattern orders.* ; topic_list_all: request 11, index 0 */
	rr_net_topic_list_t tl;
	memset(&tl, 0, sizeof(tl));
	tl.request_id = 10u;
	tl.index = 2u;
	snprintf(tl.pattern, sizeof(tl.pattern), "%s", "orders.*");
	rr_net_topic_list_encode(&tl, body, &n);
	frame("topic_list", RR_NET_FRAME_TOPIC_LIST, body, n);
	memset(&tl, 0, sizeof(tl));
	tl.request_id = 11u;
	rr_net_topic_list_encode(&tl, body, &n);
	frame("topic_list_all", RR_NET_FRAME_TOPIC_LIST, body, n);

	/* topic_info: request 10, total 5, index 2, id 0xFFFFFFFE, high bits where allowed, two extensions */
	rr_net_topic_info_t ti;
	memset(&ti, 0, sizeof(ti));
	ti.request_id = 10u;
	ti.total = 5u;
	ti.index = 2u;
	ti.topic_id = 0xFFFFFFFEu;
	ti.partition_count = 3u;
	ti.max_message_bytes = 0xFFFFFFFFu;
	ti.segment_bytes = 0x8000000000000001ull;
	ti.retention_ms = 604800000ull;
	ti.messages = 0x123456789ull;
	ti.encrypted = 1;
	ti.settings_version = 0x80000000u;
	ti.ext_version = 2u;
	snprintf(ti.name, sizeof(ti.name), "%s", "orders.v1");
	ti.exts.count = 2;
	snprintf(ti.exts.name[0], sizeof(ti.exts.name[0]), "%s", "rr_protobuf");
	snprintf(ti.exts.name[1], sizeof(ti.exts.name[1]), "%s", "audit");
	rr_net_topic_info_encode(&ti, body, &n);
	frame("topic_info", RR_NET_FRAME_TOPIC_INFO, body, n);

	/* topic_info_end: request 11, total 0, index 0, past the end */
	memset(&ti, 0, sizeof(ti));
	ti.request_id = 11u;
	rr_net_topic_info_encode(&ti, body, &n);
	frame("topic_info_end", RR_NET_FRAME_TOPIC_INFO, body, n);

	/* topic_drop: request 12, orders.v1; topic_drop_dry: request 13, dry run */
	rr_net_topic_drop_t td;
	memset(&td, 0, sizeof(td));
	td.request_id = 12u;
	snprintf(td.name, sizeof(td.name), "%s", "orders.v1");
	rr_net_topic_drop_encode(&td, body, &n);
	frame("topic_drop", RR_NET_FRAME_TOPIC_DROP, body, n);
	td.request_id = 13u;
	td.flags = RR_NET_DROP_DRY_RUN;
	rr_net_topic_drop_encode(&td, body, &n);
	frame("topic_drop_dry", RR_NET_FRAME_TOPIC_DROP, body, n);

	/* topic_drop_ok: request 12, every count distinct, the group "orders" goes with it */
	rr_net_topic_drop_ok_t tdo;
	memset(&tdo, 0, sizeof(tdo));
	tdo.request_id = 12u;
	tdo.index = 99ull;
	tdo.topic_id = 0x80000001u;
	tdo.partitions = 3u;
	tdo.messages = 1000ull;
	tdo.bytes = 0x100000000ull;
	tdo.acl_rules = 4u;
	tdo.consumers = 5u;
	tdo.cursors = 6u;
	tdo.staged_txns = 7u;
	tdo.prepared_txns = 0xFFFFFFFFu;
	tdo.group_bytes = 123456789ull;
	snprintf(tdo.group, sizeof(tdo.group), "%s", "orders");
	rr_net_topic_drop_ok_encode(&tdo, body, &n);
	frame("topic_drop_ok", RR_NET_FRAME_TOPIC_DROP_OK, body, n);

	/* topic_drop_ok_dry: request 13, dry run, the group stays */
	memset(&tdo, 0, sizeof(tdo));
	tdo.request_id = 13u;
	tdo.flags = RR_NET_DROP_DRY_RUN;
	tdo.topic_id = 9u;
	tdo.partitions = 1u;
	rr_net_topic_drop_ok_encode(&tdo, body, &n);
	frame("topic_drop_ok_dry", RR_NET_FRAME_TOPIC_DROP_OK, body, n);

	/* acl_change: request 14, expected version 0x0102030405060708, add, remove, remove principal */
	static rr_net_acl_change_t ac;
	memset(&ac, 0, sizeof(ac));
	ac.request_id = 14u;
	ac.change.expected_version = 0x0102030405060708ull;
	ac.change.count = 3;
	ac.change.rows[0].op = RR_ACL_OP_ADD;
	ac.change.rows[0].rule.actions = RR_ACL_PUBLISH | RR_ACL_CONSUME;
	snprintf(ac.change.rows[0].rule.principal, sizeof(ac.change.rows[0].rule.principal), "%s",
	         "spiffe://example.org/app/*");
	snprintf(ac.change.rows[0].rule.topic, sizeof(ac.change.rows[0].rule.topic), "%s", "orders.*");
	ac.change.rows[1].op = RR_ACL_OP_REMOVE;
	ac.change.rows[1].rule.actions = RR_ACL_ADMIN | RR_ACL_MONITOR;
	snprintf(ac.change.rows[1].rule.principal, sizeof(ac.change.rows[1].rule.principal), "%s",
	         "spiffe://example.org/ops");
	snprintf(ac.change.rows[1].rule.topic, sizeof(ac.change.rows[1].rule.topic), "%s", "*");
	ac.change.rows[2].op = RR_ACL_OP_REMOVE_PRINCIPAL;
	snprintf(ac.change.rows[2].rule.principal, sizeof(ac.change.rows[2].rule.principal), "%s",
	         "spiffe://example.org/old");
	if (rr_net_acl_change_encode(&ac, body, &n) != RR_OK) {
		return 1;
	}
	frame("acl_change", RR_NET_FRAME_ACL_CHANGE, body, n);

	/* acl_ok: request 14, version 0x8000000000000002, log index 77 */
	rr_net_acl_ok_t ao = {14u, 0x8000000000000002ull, 77ull};
	rr_net_acl_ok_encode(&ao, body);
	frame("acl_ok", RR_NET_FRAME_ACL_OK, body, RR_NET_ACL_OK_BYTES);

	/* acl_list: request 15, index 1, principal spiffe://example.org/ops; acl_list_all: request 16 */
	static rr_net_acl_list_t al;
	memset(&al, 0, sizeof(al));
	al.request_id = 15u;
	al.index = 1u;
	snprintf(al.principal, sizeof(al.principal), "%s", "spiffe://example.org/ops");
	rr_net_acl_list_encode(&al, body, &n);
	frame("acl_list", RR_NET_FRAME_ACL_LIST, body, n);
	memset(&al, 0, sizeof(al));
	al.request_id = 16u;
	rr_net_acl_list_encode(&al, body, &n);
	frame("acl_list_all", RR_NET_FRAME_ACL_LIST, body, n);

	/* acl_rule: request 15, version 9, total 3, index 1, every action */
	static rr_net_acl_rule_t ar;
	memset(&ar, 0, sizeof(ar));
	ar.request_id = 15u;
	ar.version = 9ull;
	ar.total = 3u;
	ar.index = 1u;
	ar.actions = RR_ACL_PUBLISH | RR_ACL_CONSUME | RR_ACL_ADMIN | RR_ACL_MONITOR;
	snprintf(ar.principal, sizeof(ar.principal), "%s", "spiffe://example.org/ops");
	snprintf(ar.topic, sizeof(ar.topic), "%s", "*");
	rr_net_acl_rule_encode(&ar, body, &n);
	frame("acl_rule", RR_NET_FRAME_ACL_RULE, body, n);

	/* acl_rule_end: request 16, version 9, total 0, past the end */
	memset(&ar, 0, sizeof(ar));
	ar.request_id = 16u;
	ar.version = 9ull;
	rr_net_acl_rule_encode(&ar, body, &n);
	frame("acl_rule_end", RR_NET_FRAME_ACL_RULE, body, n);

	/* begin: request 17, topic orders.v1 */
	rr_net_begin_t bg;
	memset(&bg, 0, sizeof(bg));
	bg.request_id = 17u;
	strcpy(bg.topic, "orders.v1");
	if (rr_net_begin_encode(&bg, body, &n) != RR_OK) {
		return 1;
	}
	frame("begin", RR_NET_FRAME_BEGIN, body, n);

	/* begin_ok: request 17, timeout 0x80007530 ms (high bit set) */
	rr_net_begin_ok_t bok = {17u, 0x80007530u};
	rr_net_begin_ok_encode(&bok, body);
	frame("begin_ok", RR_NET_FRAME_BEGIN_OK, body, RR_NET_BEGIN_OK_BYTES);

	/* publish_txn: request 18, IN_TXN, ack COMMIT, two messages to orders.v1: id 01..10 with value
	 * "abc", id f0..ff with an empty value */
	{
		rr_net_publish_t ph = {18u, RR_NET_PUBLISH_IN_TXN, RR_NET_ACK_COMMIT, 2u};
		rr_record_t rec;
		size_t pos = RR_NET_PUBLISH_FIXED;
		size_t m = 0;

		rr_net_publish_head_encode(&ph, body);
		memset(&rec, 0, sizeof(rec));
		for (int i = 0; i < 16; i++) {
			rec.idem_key[i] = (uint8_t) (i + 1);
		}
		rec.value = (const uint8_t *) "abc";
		rec.value_len = 3u;
		if (rr_net_publish_msg_encode("orders.v1", &rec, body + pos, sizeof(body) - pos, &m) != RR_OK) {
			return 1;
		}
		pos += m;
		memset(&rec, 0, sizeof(rec));
		for (int i = 0; i < 16; i++) {
			rec.idem_key[i] = (uint8_t) (0xF0 + i);
		}
		if (rr_net_publish_msg_encode("orders.v1", &rec, body + pos, sizeof(body) - pos, &m) != RR_OK) {
			return 1;
		}
		pos += m;
		frame("publish_txn", RR_NET_FRAME_PUBLISH, body, pos);
	}

	/* publish_alone_none: request 19, ALONE, ack NONE, one message to t: id 01..10, value 0x00 0xff */
	{
		rr_net_publish_t ph = {19u, RR_NET_PUBLISH_ALONE, RR_NET_ACK_NONE, 1u};
		rr_record_t rec;
		static const uint8_t val[2] = {0x00, 0xFF};
		size_t m = 0;

		rr_net_publish_head_encode(&ph, body);
		memset(&rec, 0, sizeof(rec));
		for (int i = 0; i < 16; i++) {
			rec.idem_key[i] = (uint8_t) (i + 1);
		}
		rec.value = val;
		rec.value_len = 2u;
		if (rr_net_publish_msg_encode("t", &rec, body + RR_NET_PUBLISH_FIXED,
		                              sizeof(body) - RR_NET_PUBLISH_FIXED, &m) != RR_OK) {
			return 1;
		}
		frame("publish_alone_none", RR_NET_FRAME_PUBLISH, body, RR_NET_PUBLISH_FIXED + m);
	}

	/* publish_ok: request 18, statuses OK, CONFLICT */
	{
		const uint8_t st[2] = {RR_NET_MSG_OK, RR_NET_MSG_CONFLICT};
		rr_net_publish_ok_encode(18u, st, 2u, body, &n);
		frame("publish_ok", RR_NET_FRAME_PUBLISH_OK, body, n);
	}

	/* commit_open: request 20, the open transaction (zero id) */
	rr_net_txn_ref_t ref;
	memset(&ref, 0, sizeof(ref));
	ref.request_id = 20u;
	rr_net_txn_ref_encode(&ref, body);
	frame("commit_open", RR_NET_FRAME_COMMIT, body, RR_NET_COMMIT_BYTES);

	/* commit_id: request 21, group 0x80000002, index 0x0102030405060708 */
	ref.request_id = 21u;
	rr_net_txn_id_make(0x80000002u, 0x0102030405060708ull, ref.id);
	rr_net_txn_ref_encode(&ref, body);
	frame("commit_id", RR_NET_FRAME_COMMIT, body, RR_NET_COMMIT_BYTES);

	/* rollback_id: request 22, the same id */
	ref.request_id = 22u;
	rr_net_txn_ref_encode(&ref, body);
	frame("rollback_id", RR_NET_FRAME_ROLLBACK, body, RR_NET_ROLLBACK_BYTES);

	/* commit_ok: request 20, index 0x8000000000000042 */
	rr_net_commit_ok_t cok = {20u, 0x8000000000000042ull};
	rr_net_commit_ok_encode(&cok, body);
	frame("commit_ok", RR_NET_FRAME_COMMIT_OK, body, RR_NET_COMMIT_OK_BYTES);

	/* rollback_ok: request 22 */
	rr_net_rollback_ok_encode(22u, body);
	frame("rollback_ok", RR_NET_FRAME_ROLLBACK_OK, body, RR_NET_ROLLBACK_OK_BYTES);

	/* prepare: request 23 */
	rr_net_prepare_encode(23u, body);
	frame("prepare", RR_NET_FRAME_PREPARE, body, RR_NET_PREPARE_BYTES);

	/* prepare_ok: request 23, group 0x80000002, index 0x0102030405060708 */
	ref.request_id = 23u;
	rr_net_prepare_ok_encode(&ref, body);
	frame("prepare_ok", RR_NET_FRAME_PREPARE_OK, body, RR_NET_PREPARE_OK_BYTES);

	/* ext_rejected: request 24, code 0x80000007, rr_protobuf, "field 3: wrong wire type" */
	rr_net_ext_rejected_t xr;
	memset(&xr, 0, sizeof(xr));
	xr.request_id = 24u;
	xr.code = 0x80000007u;
	strcpy(xr.ext, "rr_protobuf");
	strcpy(xr.text, "field 3: wrong wire type");
	if (rr_net_ext_rejected_encode(&xr, body, &n) != RR_OK) {
		return 1;
	}
	frame("ext_rejected", RR_NET_FRAME_EXT_REJECTED, body, n);

	/* ext_rejected_no_text: request 25, code 1, audit, no text */
	memset(&xr, 0, sizeof(xr));
	xr.request_id = 25u;
	xr.code = 1u;
	strcpy(xr.ext, "audit");
	if (rr_net_ext_rejected_encode(&xr, body, &n) != RR_OK) {
		return 1;
	}
	frame("ext_rejected_no_text", RR_NET_FRAME_EXT_REJECTED, body, n);

	/* Slice 4: topic alter, extension change, extension ops, sample. */

	/* topic_alter_all: request 30, orders.v1, every field, version 0x80000003, confirm reduction */
	rr_net_topic_alter_t ta;
	memset(&ta, 0, sizeof(ta));
	ta.request_id = 30u;
	ta.flags = RR_NET_ALTER_CONFIRM_REDUCTION;
	ta.mask = RR_NET_ALTER_RETENTION | RR_NET_ALTER_MAX_MESSAGE | RR_NET_ALTER_SEGMENT;
	ta.expected_version = 0x80000003u;
	ta.max_message_bytes = 0xFFFFFFFFu;
	ta.segment_bytes = 0x123456789ull;
	ta.retention_ms = 604800000ull;
	strcpy(ta.name, "orders.v1");
	if (rr_net_topic_alter_encode(&ta, body, &n) != RR_OK) {
		return 1;
	}
	frame("topic_alter_all", RR_NET_FRAME_TOPIC_ALTER, body, n);

	/* topic_alter_forever_dry: request 31, t, retention for ever only, dry run, version 7 */
	memset(&ta, 0, sizeof(ta));
	ta.request_id = 31u;
	ta.flags = RR_NET_ALTER_DRY_RUN | RR_NET_ALTER_CONFIRM_REDUCTION;
	ta.mask = RR_NET_ALTER_RETENTION;
	ta.expected_version = 7u;
	strcpy(ta.name, "t");
	if (rr_net_topic_alter_encode(&ta, body, &n) != RR_OK) {
		return 1;
	}
	frame("topic_alter_forever_dry", RR_NET_FRAME_TOPIC_ALTER, body, n);

	/* topic_alter_ok: request 30, every field distinct, retention cut from for ever to 7 days */
	rr_net_topic_alter_ok_t tao = {
	    .request_id = 30u,
	    .flags = 0,
	    .index = 0x0102030405060708ull,
	    .topic_id = 0x80000001u,
	    .settings_version = 0x80000004u,
	    .changed = RR_NET_ALTER_RETENTION | RR_NET_ALTER_SEGMENT,
	    .reductions = RR_NET_ALTER_RETENTION,
	    .old_retention_ms = 0,
	    .new_retention_ms = 604800000ull,
	    .old_max_message_bytes = 1048576u,
	    .new_max_message_bytes = 0xFFFFFFFFu,
	    .old_segment_bytes = 67108864ull,
	    .new_segment_bytes = 0x123456789ull,
	    .detach_files = 0x80000005u,
	    .detach_bytes = 0x100000000ull,
	    .detach_messages = 12345ull,
	};
	rr_net_topic_alter_ok_encode(&tao, body);
	frame("topic_alter_ok", RR_NET_FRAME_TOPIC_ALTER_OK, body, RR_NET_TOPIC_ALTER_OK_BYTES);

	/* topic_alter_ok_dry: request 31, dry run, nothing changes */
	memset(&tao, 0, sizeof(tao));
	tao.request_id = 31u;
	tao.flags = RR_NET_ALTER_DRY_RUN;
	tao.topic_id = 9u;
	tao.settings_version = 7u;
	tao.old_max_message_bytes = 1048576u;
	tao.new_max_message_bytes = 1048576u;
	tao.old_segment_bytes = 67108864ull;
	tao.new_segment_bytes = 67108864ull;
	rr_net_topic_alter_ok_encode(&tao, body);
	frame("topic_alter_ok_dry", RR_NET_FRAME_TOPIC_ALTER_OK, body, RR_NET_TOPIC_ALTER_OK_BYTES);

	/* topic_ext: request 32, orders.v1, version 0x80000002, enable rr_protobuf and audit, disable old */
	rr_net_topic_ext_t te;
	memset(&te, 0, sizeof(te));
	te.request_id = 32u;
	te.expected_version = 0x80000002u;
	strcpy(te.name, "orders.v1");
	te.enable.count = 2;
	strcpy(te.enable.name[0], "rr_protobuf");
	strcpy(te.enable.name[1], "audit");
	te.disable.count = 1;
	strcpy(te.disable.name[0], "old");
	if (rr_net_topic_ext_encode(&te, body, &n) != RR_OK) {
		return 1;
	}
	frame("topic_ext", RR_NET_FRAME_TOPIC_EXT, body, n);

	/* topic_ext_disable_dry: request 33, t, version 1, disable audit only, dry run */
	memset(&te, 0, sizeof(te));
	te.request_id = 33u;
	te.flags = RR_NET_EXT_DRY_RUN;
	te.expected_version = 1u;
	strcpy(te.name, "t");
	te.disable.count = 1;
	strcpy(te.disable.name[0], "audit");
	if (rr_net_topic_ext_encode(&te, body, &n) != RR_OK) {
		return 1;
	}
	frame("topic_ext_disable_dry", RR_NET_FRAME_TOPIC_EXT, body, n);

	/* topic_ext_ok: request 32, every field distinct */
	rr_net_topic_ext_ok_t teo = {32u, 0, 0x1122334455667788ull, 0x80000001u, 0x80000003u, 2u, 1u, 0x80000004u};
	rr_net_topic_ext_ok_encode(&teo, body);
	frame("topic_ext_ok", RR_NET_FRAME_TOPIC_EXT_OK, body, RR_NET_TOPIC_EXT_OK_BYTES);

	/* topic_ext_ok_dry: request 33, dry run, index 0 */
	rr_net_topic_ext_ok_t teo2 = {33u, RR_NET_EXT_DRY_RUN, 0, 9u, 1u, 0, 1u, 0};
	rr_net_topic_ext_ok_encode(&teo2, body);
	frame("topic_ext_ok_dry", RR_NET_FRAME_TOPIC_EXT_OK, body, RR_NET_TOPIC_EXT_OK_BYTES);

	/* ext_command: request 34, rr_protobuf show on orders.v1, body 01 00 00 00 */
	static const uint8_t show_body[4] = {1, 0, 0, 0};
	rr_net_ext_command_t xc;
	memset(&xc, 0, sizeof(xc));
	xc.request_id = 34u;
	strcpy(xc.ext, "rr_protobuf");
	strcpy(xc.op, "show");
	strcpy(xc.topic, "orders.v1");
	xc.body = show_body;
	xc.body_len = sizeof(show_body);
	if (rr_net_ext_command_encode(&xc, body, sizeof(body), &n) != RR_OK) {
		return 1;
	}
	frame("ext_command", RR_NET_FRAME_EXT_COMMAND, body, n);

	/* ext_command_global: request 35, audit stats_2, no topic, no body */
	memset(&xc, 0, sizeof(xc));
	xc.request_id = 35u;
	strcpy(xc.ext, "audit");
	strcpy(xc.op, "stats_2");
	if (rr_net_ext_command_encode(&xc, body, sizeof(body), &n) != RR_OK) {
		return 1;
	}
	frame("ext_command_global", RR_NET_FRAME_EXT_COMMAND, body, n);

	/* ext_command_ok: request 34, code 0, reply 05 00 00 00 */
	static const uint8_t ver_reply[4] = {5, 0, 0, 0};
	rr_net_ext_command_ok_t xo;
	memset(&xo, 0, sizeof(xo));
	xo.request_id = 34u;
	xo.reply = ver_reply;
	xo.reply_len = sizeof(ver_reply);
	if (rr_net_ext_command_ok_encode(&xo, body, sizeof(body), &n) != RR_OK) {
		return 1;
	}
	frame("ext_command_ok", RR_NET_FRAME_EXT_COMMAND_OK, body, n);

	/* ext_command_ok_error: request 35, code 0x80000003, "the schema is refused" */
	memset(&xo, 0, sizeof(xo));
	xo.request_id = 35u;
	xo.code = 0x80000003u;
	strcpy(xo.text, "the schema is refused");
	if (rr_net_ext_command_ok_encode(&xo, body, sizeof(body), &n) != RR_OK) {
		return 1;
	}
	frame("ext_command_ok_error", RR_NET_FRAME_EXT_COMMAND_OK, body, n);

	/* sample: request 36, orders.v1, budget 4096; sample_default: request 37, t, budget 0 */
	rr_net_sample_t sa;
	memset(&sa, 0, sizeof(sa));
	sa.request_id = 36u;
	sa.budget = 4096u;
	strcpy(sa.name, "orders.v1");
	if (rr_net_sample_encode(&sa, body, &n) != RR_OK) {
		return 1;
	}
	frame("sample", RR_NET_FRAME_SAMPLE, body, n);
	memset(&sa, 0, sizeof(sa));
	sa.request_id = 37u;
	strcpy(sa.name, "t");
	if (rr_net_sample_encode(&sa, body, &n) != RR_OK) {
		return 1;
	}
	frame("sample_default", RR_NET_FRAME_SAMPLE, body, n);

	/* sample_ok: request 36, sequence 0x8000000000000001, time 1733400000123456 us, schema 2, id
	 * 0x01..0x10, key "k1", one header trace=abc, value "hello" */
	static const uint8_t hdrs[] = {1, 0, 5, 0, 't', 'r', 'a', 'c', 'e', 3, 0, 'a', 'b', 'c'};
	rr_net_sample_ok_t so;
	memset(&so, 0, sizeof(so));
	so.request_id = 36u;
	so.count = 1;
	so.sequence = 0x8000000000000001ull;
	so.commit_time_us = 1733400000123456ull;
	so.value_size = 5;
	so.rec.payload_tag = 2u;
	for (int i = 0; i < 16; i++) {
		so.rec.idem_key[i] = (uint8_t) (i + 1);
	}
	so.rec.hdr_block = hdrs;
	so.rec.hdr_block_len = sizeof(hdrs);
	so.rec.key = (const uint8_t *) "k1";
	so.rec.key_len = 2;
	so.rec.value = (const uint8_t *) "hello";
	so.rec.value_len = 5;
	if (rr_net_sample_ok_encode(&so, body, sizeof(body), &n) != RR_OK) {
		return 1;
	}
	frame("sample_ok", RR_NET_FRAME_SAMPLE_OK, body, n);

	/* sample_ok_omitted: request 37, sequence 1, value of 70000 bytes left out, no key, no header */
	static const uint8_t no_hdrs[] = {0, 0};
	memset(&so, 0, sizeof(so));
	so.request_id = 37u;
	so.count = 1;
	so.flags = RR_NET_SAMPLE_VALUE_OMITTED;
	so.sequence = 1;
	so.commit_time_us = 1000001ull;
	so.value_size = 70000u;
	for (int i = 0; i < 16; i++) {
		so.rec.idem_key[i] = (uint8_t) (0xF0 + i);
	}
	so.rec.hdr_block = no_hdrs;
	so.rec.hdr_block_len = sizeof(no_hdrs);
	so.rec.value = (const uint8_t *) "";
	if (rr_net_sample_ok_encode(&so, body, sizeof(body), &n) != RR_OK) {
		return 1;
	}
	frame("sample_ok_omitted", RR_NET_FRAME_SAMPLE_OK, body, n);

	/* sample_ok_empty: request 38, a topic with no message */
	memset(&so, 0, sizeof(so));
	so.request_id = 38u;
	if (rr_net_sample_ok_encode(&so, body, sizeof(body), &n) != RR_OK) {
		return 1;
	}
	frame("sample_ok_empty", RR_NET_FRAME_SAMPLE_OK, body, n);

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
