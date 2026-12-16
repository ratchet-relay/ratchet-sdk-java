/*
 * Writes frame test vectors made by the server's own C codecs, so the Java codec is tested against
 * the reference and not only against itself. Build and run with gen-frame-vectors.sh.
 *
 * Output, one vector per line ('#' starts a comment):
 *   frame NAME HEX               a whole frame (header and body) from the C encoders
 *   header VERDICT HEX           16 header bytes and what rr_net_frame_header_decode says: ok or corrupt
 *   check FRAME NAME VERDICT HEX a body and what the C decoder of FRAME says about it: ok or corrupt
 */
#include <inttypes.h>
#include <stdbool.h>
#include <stdio.h>
#include <string.h>

#include "ratchet/core/endian.h"
#include "ratchet/format/acl.h"
#include "ratchet/format/hdrblock.h"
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

/* check FRAME NAME VERDICT HEX: a body and what the C decoder says about it. */
static void check(const char *frame_name, const char *name, bool ok, const uint8_t *body, size_t len)
{
	printf("check %s %s %s ", frame_name, name, ok ? "ok" : "corrupt");
	hex(body, len);
	printf("\n");
}

/* A BATCH body as a client reads it: the head, every entry, then the end. */
static bool batch_ok(const uint8_t *body, size_t len)
{
	rr_net_batch_t b;
	rr_net_batch_iter_t it;
	rr_net_batch_entry_t e;

	if (rr_net_batch_decode(body, len, &b, &it) != RR_OK) {
		return false;
	}
	for (uint32_t i = 0; i < b.count; i++) {
		if (rr_net_batch_next(&it, &e) != RR_OK) {
			return false;
		}
	}
	return rr_net_batch_finish(&it) == RR_OK;
}

static bool subscribe_ok_ok(const uint8_t *body, size_t len)
{
	rr_net_subscribe_ok_t m;
	return rr_net_subscribe_ok_decode(body, len, &m) == RR_OK;
}

static bool seek_ok_ok(const uint8_t *body, size_t len)
{
	rr_net_seek_ok_t m;
	return rr_net_seek_ok_decode(body, len, &m) == RR_OK;
}

static bool topic_info_ok(const uint8_t *body, size_t len)
{
	static rr_net_topic_info_t m;
	return rr_net_topic_info_decode(body, len, &m) == RR_OK;
}

static bool topic_drop_ok_ok(const uint8_t *body, size_t len)
{
	static rr_net_topic_drop_ok_t m;
	return rr_net_topic_drop_ok_decode(body, len, &m) == RR_OK;
}

static bool topic_alter_ok_ok(const uint8_t *body, size_t len)
{
	rr_net_topic_alter_ok_t m;
	return rr_net_topic_alter_ok_decode(body, len, &m) == RR_OK;
}

static bool group_info_ok(const uint8_t *body, size_t len)
{
	static rr_net_group_info_t m;
	return rr_net_group_info_decode(body, len, &m) == RR_OK;
}

static bool health_ok_ok(const uint8_t *body, size_t len)
{
	rr_net_health_ok_t m;
	return rr_net_health_ok_decode(body, len, &m) == RR_OK;
}

static bool node_list_ok_ok(const uint8_t *body, size_t len)
{
	static rr_net_node_list_ok_t m;
	return rr_net_node_list_ok_decode(body, len, &m) == RR_OK;
}

static bool found_ok_ok(const uint8_t *body, size_t len)
{
	uint32_t id;
	return rr_net_found_id_decode(body, len, &id) == RR_OK;
}

static bool member_ok_ok(const uint8_t *body, size_t len)
{
	uint32_t id;
	int32_t node;
	return rr_net_member_ok_decode(body, len, &id, &node) == RR_OK;
}

static bool leader_transfer_ok_ok(const uint8_t *body, size_t len)
{
	rr_net_leader_transfer_ok_t m;
	return rr_net_leader_transfer_ok_decode(body, len, &m) == RR_OK;
}

static bool setting_ok_ok(const uint8_t *body, size_t len)
{
	uint32_t id;
	uint8_t flags;
	return rr_net_setting_ok_decode(body, len, &id, &flags) == RR_OK;
}

/* Appends one BATCH entry at *pos: its head, then the record. Returns false when it does not fit. */
static bool batch_entry(uint8_t *body, size_t cap, size_t *pos, uint64_t sequence, uint64_t time_us,
                        uint8_t flags, const rr_record_t *rec)
{
	rr_net_batch_entry_t e;
	size_t n = 0;

	if (cap - *pos < RR_NET_BATCH_ENTRY_FIXED) {
		return false;
	}
	memset(&e, 0, sizeof(e));
	e.sequence = sequence;
	e.commit_time_us = time_us;
	e.flags = flags;
	rr_net_batch_entry_head_encode(&e, body + *pos);
	*pos += RR_NET_BATCH_ENTRY_FIXED;
	if (rr_record_encode(rec, body + *pos, cap - *pos, &n) != RR_OK) {
		return false;
	}
	*pos += n;
	return true;
}

/*
 * A BATCH body as batch_one (subscription 7, generation 3, delivery count 1, sequence 10, time
 * 1733400000123456 us, first and last of its transaction, id 0x01..0x10, empty value) whose one
 * record carries the given header block as is: rr_record_encode checks a block, so the record is
 * made with an empty one and the block is put in its place. Returns its size, 0 when it does not
 * fit.
 */
static size_t batch_with_block(uint8_t *body, size_t cap, const uint8_t *block, size_t block_len)
{
	rr_net_batch_t bh;
	rr_record_t rec;
	size_t pos = RR_NET_BATCH_FIXED;

	memset(&bh, 0, sizeof(bh));
	bh.subscription_id = 7u;
	bh.generation = 3u;
	bh.delivery_count = 1;
	bh.first_sequence = 10;
	bh.count = 1;
	rr_net_batch_head_encode(&bh, body);
	memset(&rec, 0, sizeof(rec));
	for (int i = 0; i < 16; i++) {
		rec.idem_key[i] = (uint8_t) (i + 1);
	}
	rec.value = (const uint8_t *) "";
	if (!batch_entry(body, cap, &pos, 10, 1733400000123456ull,
	                 RR_NET_DELIVER_TXN_FIRST | RR_NET_DELIVER_TXN_LAST, &rec)) {
		return 0;
	}
	/* The empty block (2 bytes), then key and value lengths (4 each, zero). */
	pos = RR_NET_BATCH_FIXED + RR_NET_BATCH_ENTRY_FIXED + RR_RECORD_FIXED_BYTES;
	if (cap - pos < block_len + 8u) {
		return 0;
	}
	memcpy(body + pos, block, block_len);
	memset(body + pos + block_len, 0, 8);
	return pos + block_len + 8u;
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
	    .max_in_flight = 256u,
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

	/* topic_info: request 10, total 5, index 2, id 0xFFFFFFFE, high bits where allowed, group
	 * orders-eu, two extensions */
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
	snprintf(ti.group, sizeof(ti.group), "%s", "orders-eu");
	ti.exts.count = 2;
	snprintf(ti.exts.name[0], sizeof(ti.exts.name[0]), "%s", "rr_protobuf");
	snprintf(ti.exts.name[1], sizeof(ti.exts.name[1]), "%s", "audit");
	rr_net_topic_info_encode(&ti, body, &n);
	frame("topic_info", RR_NET_FRAME_TOPIC_INFO, body, n);
	check("topic_info", "valid", topic_info_ok(body, n), body, n);
	{
		/* The same topic with a group name of 255 bytes (the most) and of 256 bytes. */
		static uint8_t big[RR_NET_TOPIC_INFO_MAX_BYTES + 1u];
		size_t bn = 0;
		rr_net_topic_info_t tg = ti;

		memset(tg.group, 'g', RR_NET_TOPIC_NAME_BYTES);
		tg.group[RR_NET_TOPIC_NAME_BYTES] = '\0';
		rr_net_topic_info_encode(&tg, big, &bn);
		check("topic_info", "group_255", topic_info_ok(big, bn), big, bn);
		big[60] = 0x00;
		big[61] = 0x01; /* group length 256: the bytes are there, the length is above the limit */
		big[bn] = 'g';
		check("topic_info", "group_256", topic_info_ok(big, bn + 1u), big, bn + 1u);

		/* No group name: C accepts it (a node with no row for the group sends one). */
		tg.group[0] = '\0';
		rr_net_topic_info_encode(&tg, big, &bn);
		check("topic_info", "group_empty", topic_info_ok(big, bn), big, bn);

		/* A group length that runs past the end of the body. */
		memcpy(big, body, n);
		big[60] = 0xFF;
		big[61] = 0x00;
		check("topic_info", "group_past_end", topic_info_ok(big, n), big, n);

		/* The old 60-byte layout: the name length is read again at 60 and nothing fits. */
		rr_net_topic_info_t old = ti;
		old.group[0] = '\0';
		old.exts.count = 0;
		rr_net_topic_info_encode(&old, big, &bn);
		memmove(big + 60, big + 62, bn - 62u);
		check("topic_info", "old_layout", topic_info_ok(big, bn - 2u), big, bn - 2u);
	}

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

	/* topic_drop_ok_not_hosted: request 12, the answering node does not run the group, so the
	 * counts are 0; the topic id, partitions, ACL rules and the group are filled */
	memset(&tdo, 0, sizeof(tdo));
	tdo.request_id = 12u;
	tdo.flags = RR_NET_DROP_NOT_HOSTED;
	tdo.index = 99ull;
	tdo.topic_id = 0x80000001u;
	tdo.partitions = 3u;
	tdo.acl_rules = 4u;
	snprintf(tdo.group, sizeof(tdo.group), "%s", "orders");
	rr_net_topic_drop_ok_encode(&tdo, body, &n);
	frame("topic_drop_ok_not_hosted", RR_NET_FRAME_TOPIC_DROP_OK, body, n);

	/* check topic_drop_ok: the flag bits the C decoder takes (DRY_RUN, NOT_HOSTED, both) and
	 * the first unknown one and the top one, which it refuses */
	check("topic_drop_ok", "not_hosted", topic_drop_ok_ok(body, n), body, n);
	rr_put_le16(body + 4, RR_NET_DROP_DRY_RUN | RR_NET_DROP_NOT_HOSTED);
	check("topic_drop_ok", "dry_not_hosted", topic_drop_ok_ok(body, n), body, n);
	rr_put_le16(body + 4, RR_NET_DROP_DRY_RUN);
	check("topic_drop_ok", "dry", topic_drop_ok_ok(body, n), body, n);
	rr_put_le16(body + 4, 4u);
	check("topic_drop_ok", "flag_4", topic_drop_ok_ok(body, n), body, n);
	rr_put_le16(body + 4, 0x8000u);
	check("topic_drop_ok", "flag_top", topic_drop_ok_ok(body, n), body, n);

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

	/* publish_headers: request 21, ALONE, ack COMMIT, one message to t: id 01..10, value "v", three
	 * headers in this order from rr_hdrblock_encode: trace-id=abc, Empty with an empty value, big
	 * with 512 bytes of 0x5a */
	{
		rr_net_publish_t ph = {21u, RR_NET_PUBLISH_ALONE, RR_NET_ACK_COMMIT, 1u};
		static uint8_t big[RR_HDR_VALUE_MAX];
		static uint8_t block[RR_HDRBLOCK_MAX_BYTES];
		rr_header_t h[3];
		rr_record_t rec;
		size_t blen = 0;
		size_t m = 0;

		memset(big, 0x5A, sizeof(big));
		memset(h, 0, sizeof(h));
		h[0].name = "trace-id";
		h[0].name_len = 8;
		h[0].value = (const uint8_t *) "abc";
		h[0].value_len = 3;
		h[1].name = "Empty";
		h[1].name_len = 5;
		h[2].name = "big";
		h[2].name_len = 3;
		h[2].value = big;
		h[2].value_len = RR_HDR_VALUE_MAX;
		if (rr_hdrblock_encode(h, 3, block, sizeof(block), &blen) != RR_OK) {
			return 1;
		}
		rr_net_publish_head_encode(&ph, body);
		memset(&rec, 0, sizeof(rec));
		for (int i = 0; i < 16; i++) {
			rec.idem_key[i] = (uint8_t) (i + 1);
		}
		rec.hdr_block = block;
		rec.hdr_block_len = blen;
		rec.value = (const uint8_t *) "v";
		rec.value_len = 1u;
		if (rr_net_publish_msg_encode("t", &rec, body + RR_NET_PUBLISH_FIXED,
		                              sizeof(body) - RR_NET_PUBLISH_FIXED, &m) != RR_OK) {
			return 1;
		}
		frame("publish_headers", RR_NET_FRAME_PUBLISH, body, RR_NET_PUBLISH_FIXED + m);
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

	/* topic_alter_ok_not_hosted: request 30, retention cut from for ever to 7 days by a node
	 * that does not run the group, so the files a retention pass would remove are 0 */
	memset(&tao, 0, sizeof(tao));
	tao.request_id = 30u;
	tao.flags = RR_NET_ALTER_NOT_HOSTED;
	tao.index = 0x0102030405060708ull;
	tao.topic_id = 0x80000001u;
	tao.settings_version = 0x80000004u;
	tao.changed = RR_NET_ALTER_RETENTION;
	tao.reductions = RR_NET_ALTER_RETENTION;
	tao.new_retention_ms = 604800000ull;
	tao.old_max_message_bytes = 1048576u;
	tao.new_max_message_bytes = 1048576u;
	tao.old_segment_bytes = 67108864ull;
	tao.new_segment_bytes = 67108864ull;
	rr_net_topic_alter_ok_encode(&tao, body);
	frame("topic_alter_ok_not_hosted", RR_NET_FRAME_TOPIC_ALTER_OK, body,
	      RR_NET_TOPIC_ALTER_OK_BYTES);

	/* check topic_alter_ok: the flag bits the C decoder takes (DRY_RUN, NOT_HOSTED, both), and
	 * CONFIRM_REDUCTION (a request bit only), the first unknown bit and the top one, refused */
	n = RR_NET_TOPIC_ALTER_OK_BYTES;
	check("topic_alter_ok", "not_hosted", topic_alter_ok_ok(body, n), body, n);
	rr_put_le16(body + 4, RR_NET_ALTER_DRY_RUN | RR_NET_ALTER_NOT_HOSTED);
	check("topic_alter_ok", "dry_not_hosted", topic_alter_ok_ok(body, n), body, n);
	rr_put_le16(body + 4, RR_NET_ALTER_DRY_RUN);
	check("topic_alter_ok", "dry", topic_alter_ok_ok(body, n), body, n);
	rr_put_le16(body + 4, RR_NET_ALTER_CONFIRM_REDUCTION);
	check("topic_alter_ok", "flag_2", topic_alter_ok_ok(body, n), body, n);
	rr_put_le16(body + 4, 8u);
	check("topic_alter_ok", "flag_8", topic_alter_ok_ok(body, n), body, n);
	rr_put_le16(body + 4, 0x8000u);
	check("topic_alter_ok", "flag_top", topic_alter_ok_ok(body, n), body, n);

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

	/* sample_ok_omitted_headers: request 39, sequence 2, time 1000002 us, value of 70000 bytes left
	 * out, id 0x21..0x30, headers Trace-Id=abc and tenant=t1 (sent also when the value is left out) */
	{
		static uint8_t block[64];
		rr_header_t h[2];
		size_t blen = 0;

		memset(h, 0, sizeof(h));
		h[0].name = "Trace-Id";
		h[0].name_len = 8;
		h[0].value = (const uint8_t *) "abc";
		h[0].value_len = 3;
		h[1].name = "tenant";
		h[1].name_len = 6;
		h[1].value = (const uint8_t *) "t1";
		h[1].value_len = 2;
		if (rr_hdrblock_encode(h, 2, block, sizeof(block), &blen) != RR_OK) {
			return 1;
		}
		memset(&so, 0, sizeof(so));
		so.request_id = 39u;
		so.count = 1;
		so.flags = RR_NET_SAMPLE_VALUE_OMITTED;
		so.sequence = 2;
		so.commit_time_us = 1000002ull;
		so.value_size = 70000u;
		for (int i = 0; i < 16; i++) {
			so.rec.idem_key[i] = (uint8_t) (0x21 + i);
		}
		so.rec.hdr_block = block;
		so.rec.hdr_block_len = blen;
		so.rec.value = (const uint8_t *) "";
		if (rr_net_sample_ok_encode(&so, body, sizeof(body), &n) != RR_OK) {
			return 1;
		}
		frame("sample_ok_omitted_headers", RR_NET_FRAME_SAMPLE_OK, body, n);
	}

	/* sample_ok_empty: request 38, a topic with no message */
	memset(&so, 0, sizeof(so));
	so.request_id = 38u;
	if (rr_net_sample_ok_encode(&so, body, sizeof(body), &n) != RR_OK) {
		return 1;
	}
	frame("sample_ok_empty", RR_NET_FRAME_SAMPLE_OK, body, n);

	/* Slice 5: subscribe, batches, acks, seeks. */
	/* subscribe: request 40, BATCH form, RESUME, billing on orders.v1, 500 messages, 65536 bytes */
	rr_net_subscribe_t sub;
	memset(&sub, 0, sizeof(sub));
	sub.request_id = 40u;
	sub.form = RR_NET_SUB_BATCH;
	sub.start = RR_NET_START_RESUME;
	sub.batch_max_messages = 500u;
	sub.batch_max_bytes = 65536u;
	strcpy(sub.name, "billing");
	strcpy(sub.topic, "orders.v1");
	if (rr_net_subscribe_encode(&sub, body, &n) != RR_OK) {
		return 1;
	}
	frame("subscribe", RR_NET_FRAME_SUBSCRIBE, body, n);

	/* subscribe_default: request 41, s on t, server defaults */
	memset(&sub, 0, sizeof(sub));
	sub.request_id = 41u;
	sub.form = RR_NET_SUB_BATCH;
	sub.start = RR_NET_START_RESUME;
	strcpy(sub.name, "s");
	strcpy(sub.topic, "t");
	if (rr_net_subscribe_encode(&sub, body, &n) != RR_OK) {
		return 1;
	}
	frame("subscribe_default", RR_NET_FRAME_SUBSCRIBE, body, n);

	/* subscribe_earliest: request 49, EARLIEST, s on t, server defaults */
	memset(&sub, 0, sizeof(sub));
	sub.request_id = 49u;
	sub.form = RR_NET_SUB_BATCH;
	sub.start = RR_NET_START_EARLIEST;
	strcpy(sub.name, "s");
	strcpy(sub.topic, "t");
	if (rr_net_subscribe_encode(&sub, body, &n) != RR_OK) {
		return 1;
	}
	frame("subscribe_earliest", RR_NET_FRAME_SUBSCRIBE, body, n);

	/* subscribe_latest: request 50, LATEST, s on t, server defaults */
	sub.request_id = 50u;
	sub.start = RR_NET_START_LATEST;
	if (rr_net_subscribe_encode(&sub, body, &n) != RR_OK) {
		return 1;
	}
	frame("subscribe_latest", RR_NET_FRAME_SUBSCRIBE, body, n);

	/* subscribe_ok: request 40, subscription 0x80000001, generation 0x80000002, cursor
	 * 0x8000000000000003, 500 messages, 0x80000004 bytes */
	rr_net_subscribe_ok_t sok;
	memset(&sok, 0, sizeof(sok));
	sok.request_id = 40u;
	sok.subscription_id = 0x80000001u;
	sok.generation = 0x80000002u;
	sok.cursor = 0x8000000000000003ull;
	sok.batch_max_messages = 500u;
	sok.batch_max_bytes = 0x80000004u;
	rr_net_subscribe_ok_encode(&sok, body);
	frame("subscribe_ok", RR_NET_FRAME_SUBSCRIBE_OK, body, RR_NET_SUBSCRIBE_OK_BYTES);
	check("subscribe_ok", "valid", subscribe_ok_ok(body, RR_NET_SUBSCRIBE_OK_BYTES), body,
	      RR_NET_SUBSCRIBE_OK_BYTES);
	check("subscribe_ok", "short", subscribe_ok_ok(body, RR_NET_SUBSCRIBE_OK_BYTES - 1u), body,
	      RR_NET_SUBSCRIBE_OK_BYTES - 1u);
	body[28] = 1;
	check("subscribe_ok", "flags", subscribe_ok_ok(body, RR_NET_SUBSCRIBE_OK_BYTES), body,
	      RR_NET_SUBSCRIBE_OK_BYTES);
	body[28] = 0;
	body[31] = 1;
	check("subscribe_ok", "reserved", subscribe_ok_ok(body, RR_NET_SUBSCRIBE_OK_BYTES), body,
	      RR_NET_SUBSCRIBE_OK_BYTES);

	/* ack: request 42, subscription 0x80000001, generation 0xFFFFFFFF, sequence 0x8000000000000004 */
	rr_net_ack_t ack = {42u, 0x80000001u, 0xFFFFFFFFu, 0x8000000000000004ull};
	rr_net_ack_encode(&ack, body);
	frame("ack", RR_NET_FRAME_ACK, body, RR_NET_ACK_BYTES);

	/* seek_sequence: request 43, subscription 7, sequence 0x8000000000000005; seek_earliest: 44;
	 * seek_latest: 45; seek_time: 46, 1733400000123456 us */
	rr_net_seek_t sk = {43u, 7u, RR_NET_SEEK_SEQUENCE, 0x8000000000000005ull};
	rr_net_seek_encode(&sk, body);
	frame("seek_sequence", RR_NET_FRAME_SEEK, body, RR_NET_SEEK_BYTES);
	sk = (rr_net_seek_t) {44u, 7u, RR_NET_SEEK_EARLIEST, 0};
	rr_net_seek_encode(&sk, body);
	frame("seek_earliest", RR_NET_FRAME_SEEK, body, RR_NET_SEEK_BYTES);
	sk = (rr_net_seek_t) {45u, 7u, RR_NET_SEEK_LATEST, 0};
	rr_net_seek_encode(&sk, body);
	frame("seek_latest", RR_NET_FRAME_SEEK, body, RR_NET_SEEK_BYTES);
	sk = (rr_net_seek_t) {46u, 7u, RR_NET_SEEK_TIME, 1733400000123456ull};
	rr_net_seek_encode(&sk, body);
	frame("seek_time", RR_NET_FRAME_SEEK, body, RR_NET_SEEK_BYTES);

	/* seek_ok: request 43, generation 0x80000006, cursor 0x8000000000000004 */
	rr_net_seek_ok_t sko = {43u, 0x80000006u, 0x8000000000000004ull};
	rr_net_seek_ok_encode(&sko, body);
	frame("seek_ok", RR_NET_FRAME_SEEK_OK, body, RR_NET_SEEK_OK_BYTES);
	check("seek_ok", "valid", seek_ok_ok(body, RR_NET_SEEK_OK_BYTES), body, RR_NET_SEEK_OK_BYTES);
	check("seek_ok", "short", seek_ok_ok(body, RR_NET_SEEK_OK_BYTES - 1u), body, RR_NET_SEEK_OK_BYTES - 1u);

	/* batch_one: subscription 7, generation 3, delivery count 1, one message: sequence 10, time
	 * 1733400000123456 us, first and last of its transaction, no schema, id 0x01..0x10, value "hello" */
	static const uint8_t no_hdr[] = {0, 0};
	rr_record_t rec;
	rr_net_batch_t bh;
	size_t pos;
	memset(&rec, 0, sizeof(rec));
	for (int i = 0; i < 16; i++) {
		rec.idem_key[i] = (uint8_t) (i + 1);
	}
	rec.hdr_block = no_hdr;
	rec.hdr_block_len = sizeof(no_hdr);
	rec.value = (const uint8_t *) "hello";
	rec.value_len = 5;
	memset(&bh, 0, sizeof(bh));
	bh.subscription_id = 7u;
	bh.generation = 3u;
	bh.delivery_count = 1;
	bh.first_sequence = 10;
	bh.count = 1;
	rr_net_batch_head_encode(&bh, body);
	pos = RR_NET_BATCH_FIXED;
	if (!batch_entry(body, sizeof(body), &pos, 10, 1733400000123456ull,
	                 RR_NET_DELIVER_TXN_FIRST | RR_NET_DELIVER_TXN_LAST, &rec)) {
		return 1;
	}
	frame("batch_one", RR_NET_FRAME_BATCH, body, pos);

	/* What the C decoder refuses, made from batch_one. */
	uint8_t bad[4096];
	size_t one = pos;
	check("batch", "valid", batch_ok(body, one), body, one);
	check("batch", "short", batch_ok(body, one - 1u), body, one - 1u);
	check("batch", "head_only", batch_ok(body, RR_NET_BATCH_FIXED), body, RR_NET_BATCH_FIXED);
	memcpy(bad, body, one);
	bad[one] = 0;
	check("batch", "trailing_byte", batch_ok(bad, one + 1u), bad, one + 1u);
	memcpy(bad, body, one);
	rr_put_le32(bad + 20, 0);
	check("batch", "count_zero", batch_ok(bad, one), bad, one);
	memcpy(bad, body, one);
	rr_put_le32(bad + 20, RR_NET_BATCH_COUNT_MAX + 1u);
	check("batch", "count_above_max", batch_ok(bad, one), bad, one);
	memcpy(bad, body, one);
	rr_put_le32(bad + 20, 2);
	check("batch", "count_above_entries", batch_ok(bad, one), bad, one);
	memcpy(bad, body, one);
	bad[9] = 1;
	check("batch", "reserved", batch_ok(bad, one), bad, one);
	memcpy(bad, body, one);
	bad[RR_NET_BATCH_FIXED + 17] = 1;
	check("batch", "entry_reserved", batch_ok(bad, one), bad, one);
	memcpy(bad, body, one);
	bad[RR_NET_BATCH_FIXED + RR_NET_BATCH_ENTRY_FIXED] = 1;
	check("batch", "offset_delta", batch_ok(bad, one), bad, one);
	memcpy(bad, body, one);
	bad[RR_NET_BATCH_FIXED + RR_NET_BATCH_ENTRY_FIXED + 4] = 1;
	check("batch", "sequence_delta", batch_ok(bad, one), bad, one);
	memcpy(bad, body, one);
	bad[RR_NET_BATCH_FIXED + RR_NET_BATCH_ENTRY_FIXED + 8] = 1;
	check("batch", "time_delta", batch_ok(bad, one), bad, one);
	/* Flags the server does not set are not checked by the decoder. */
	memcpy(bad, body, one);
	bad[8] = 0xF8;
	bad[RR_NET_BATCH_FIXED + 16] = 0xF8;
	check("batch", "unknown_flags", batch_ok(bad, one), bad, one);

	/* batch_many: subscription 0x80000001, generation 0x80000002, redelivered, delivery count 2,
	 * three messages from sequence 0x8000000000000001, the first two sent before (each entry carries
	 * its own redelivered flag, as server_deliver.c sets it since 9fe9e03):
	 *   1: time 1000001 us, redelivered, first of its transaction, schema 2, id 0x01..0x10, key
	 *      "k1", header trace=abc, value "a"
	 *   2: time 1000002 us, redelivered, no schema, id 0x11..0x20, empty value
	 *   3: time 1000003 us, last of its transaction, schema 0xFFFFFFFF, id 0x21..0x30, value "ccc" */
	static const uint8_t trace_hdr[] = {1, 0, 5, 0, 't', 'r', 'a', 'c', 'e', 3, 0, 'a', 'b', 'c'};
	memset(&bh, 0, sizeof(bh));
	bh.subscription_id = 0x80000001u;
	bh.generation = 0x80000002u;
	bh.flags = RR_NET_DELIVER_REDELIVERED;
	bh.delivery_count = 2;
	bh.first_sequence = 0x8000000000000001ull;
	bh.count = 3;
	rr_net_batch_head_encode(&bh, body);
	pos = RR_NET_BATCH_FIXED;
	memset(&rec, 0, sizeof(rec));
	rec.payload_tag = 2u;
	for (int i = 0; i < 16; i++) {
		rec.idem_key[i] = (uint8_t) (i + 1);
	}
	rec.hdr_block = trace_hdr;
	rec.hdr_block_len = sizeof(trace_hdr);
	rec.key = (const uint8_t *) "k1";
	rec.key_len = 2;
	rec.value = (const uint8_t *) "a";
	rec.value_len = 1;
	if (!batch_entry(body, sizeof(body), &pos, 0x8000000000000001ull, 1000001ull,
	                 RR_NET_DELIVER_REDELIVERED | RR_NET_DELIVER_TXN_FIRST, &rec)) {
		return 1;
	}
	memset(&rec, 0, sizeof(rec));
	for (int i = 0; i < 16; i++) {
		rec.idem_key[i] = (uint8_t) (0x11 + i);
	}
	rec.hdr_block = no_hdr;
	rec.hdr_block_len = sizeof(no_hdr);
	rec.value = (const uint8_t *) "";
	if (!batch_entry(body, sizeof(body), &pos, 0x8000000000000002ull, 1000002ull,
	                 RR_NET_DELIVER_REDELIVERED, &rec)) {
		return 1;
	}
	memset(&rec, 0, sizeof(rec));
	rec.payload_tag = 0xFFFFFFFFu;
	for (int i = 0; i < 16; i++) {
		rec.idem_key[i] = (uint8_t) (0x21 + i);
	}
	rec.hdr_block = no_hdr;
	rec.hdr_block_len = sizeof(no_hdr);
	rec.value = (const uint8_t *) "ccc";
	rec.value_len = 3;
	if (!batch_entry(body, sizeof(body), &pos, 0x8000000000000003ull, 1000003ull, RR_NET_DELIVER_TXN_LAST,
	                 &rec)) {
		return 1;
	}
	frame("batch_many", RR_NET_FRAME_BATCH, body, pos);
	check("batch", "many", batch_ok(body, pos), body, pos);

	/* batch_broker_headers: as batch_one with sequence 11, id 0x31..0x40, value "w" and headers
	 * from rr_hdrblock_encode: rr.hop=0x01 (a name the broker keeps) and Trace=xyz */
	{
		static uint8_t block[64];
		static const uint8_t hop[1] = {1};
		rr_header_t h[2];
		size_t blen = 0;

		memset(h, 0, sizeof(h));
		h[0].name = "rr.hop";
		h[0].name_len = 6;
		h[0].value = hop;
		h[0].value_len = 1;
		h[1].name = "Trace";
		h[1].name_len = 5;
		h[1].value = (const uint8_t *) "xyz";
		h[1].value_len = 3;
		if (rr_hdrblock_encode(h, 2, block, sizeof(block), &blen) != RR_OK) {
			return 1;
		}
		memset(&bh, 0, sizeof(bh));
		bh.subscription_id = 7u;
		bh.generation = 3u;
		bh.delivery_count = 1;
		bh.first_sequence = 11;
		bh.count = 1;
		rr_net_batch_head_encode(&bh, body);
		pos = RR_NET_BATCH_FIXED;
		memset(&rec, 0, sizeof(rec));
		for (int i = 0; i < 16; i++) {
			rec.idem_key[i] = (uint8_t) (0x31 + i);
		}
		rec.hdr_block = block;
		rec.hdr_block_len = blen;
		rec.value = (const uint8_t *) "w";
		rec.value_len = 1;
		if (!batch_entry(body, sizeof(body), &pos, 11, 1733400000123456ull,
		                 RR_NET_DELIVER_TXN_FIRST | RR_NET_DELIVER_TXN_LAST, &rec)) {
			return 1;
		}
		frame("batch_broker_headers", RR_NET_FRAME_BATCH, body, pos);
		check("batch", "broker_headers", batch_ok(body, pos), body, pos);
	}

	/* Header blocks the C decoder refuses (rr_hdrblock_parse), each in a batch as batch_one, and a
	 * value of the longest size, which it accepts. */
	{
		static const uint8_t name_char[] = {1, 0, 5, 0, 't', 'r', ' ', 'c', 'e', 0, 0};
		static const uint8_t name_empty[] = {1, 0, 0, 0, 0, 0};
		static uint8_t value_long[2 + 2 + 1 + 2 + RR_HDR_VALUE_MAX + 1];
		size_t len;

		len = batch_with_block(body, sizeof(body), name_char, sizeof(name_char));
		if (len == 0) {
			return 1;
		}
		check("batch", "header_name_char", batch_ok(body, len), body, len);
		len = batch_with_block(body, sizeof(body), name_empty, sizeof(name_empty));
		if (len == 0) {
			return 1;
		}
		check("batch", "header_name_empty", batch_ok(body, len), body, len);
		memset(value_long, 0x61, sizeof(value_long));
		rr_put_le16(value_long, 1);
		rr_put_le16(value_long + 2, 1);
		value_long[4] = 'v';
		rr_put_le16(value_long + 5, RR_HDR_VALUE_MAX + 1u);
		len = batch_with_block(body, sizeof(body), value_long, sizeof(value_long));
		if (len == 0) {
			return 1;
		}
		check("batch", "header_value_above_max", batch_ok(body, len), body, len);
		rr_put_le16(value_long + 5, RR_HDR_VALUE_MAX);
		len = batch_with_block(body, sizeof(body), value_long, sizeof(value_long) - 1u);
		if (len == 0) {
			return 1;
		}
		check("batch", "header_value_max", batch_ok(body, len), body, len);
	}

	/* group_list: request 47, index 0x80000001 */
	rr_net_group_list_t gl = {47u, 0x80000001u};
	rr_net_group_list_encode(&gl, body);
	frame("group_list", RR_NET_FRAME_GROUP_LIST, body, RR_NET_GROUP_LIST_BYTES);

	/* group_info: request 47, 3 groups, index 2, applied 0x8000000000000007, leader 0x80000002 (the
	 * second member), 0x80000003 topics, txlog 0x8000000000000004 bytes, degraded and hosted, name
	 * "g1", zone "z", tags "a" and "bb", members: node 5 voting answering, ok, port 7443, age 0, host
	 * "n1"; node 0x80000002 voting leader read-only, degraded, port 0x8001, reasons 0x80000003, age
	 * 1500, host "n2.example"; node 9, learner, no report, port 1, host "::1" */
	static rr_net_group_info_t gi;
	memset(&gi, 0, sizeof(gi));
	gi.request_id = 47u;
	gi.count = 3u;
	gi.index = 2u;
	gi.cluster_applied = 0x8000000000000007ull;
	gi.leader = (int32_t) 0x80000002u;
	gi.topic_count = 0x80000003u;
	gi.txlog_bytes = 0x8000000000000004ull;
	gi.flags = RR_NET_GROUP_DEGRADED | RR_NET_GROUP_HOSTED;
	strcpy(gi.name, "g1");
	strcpy(gi.zone, "z");
	gi.tag_count = 2;
	strcpy(gi.tags[0], "a");
	strcpy(gi.tags[1], "bb");
	gi.member_count = 3;
	gi.members[0] = (rr_net_node_row_t) {5, RR_NET_NODE_VOTING | RR_NET_NODE_SELF, RR_NET_HEALTH_STATE_OK, 7443u,
	                                     0u, 0u, "n1"};
	gi.members[1] = (rr_net_node_row_t) {(int32_t) 0x80000002u,
	                                     RR_NET_NODE_VOTING | RR_NET_NODE_LEADER | RR_NET_NODE_READ_ONLY,
	                                     RR_NET_HEALTH_STATE_DEGRADED, 0x8001u, 0x80000003u, 1500u, "n2.example"};
	gi.members[2] = (rr_net_node_row_t) {9, 0, RR_NET_NODE_STATE_UNKNOWN, 1u, 0u, RR_NET_NODE_AGE_NONE, "::1"};
	if (rr_net_group_info_encode(&gi, body, &n) != RR_OK) {
		return 1;
	}
	frame("group_info", RR_NET_FRAME_GROUP_INFO, body, n);
	check("group_info", "valid", group_info_ok(body, n), body, n);
	check("group_info", "short", group_info_ok(body, n - 1u), body, n - 1u);
	check("group_info", "head_only", group_info_ok(body, RR_NET_GROUP_INFO_FIXED), body, RR_NET_GROUP_INFO_FIXED);
	check("group_info", "below_head", group_info_ok(body, RR_NET_GROUP_INFO_FIXED - 1u), body,
	      RR_NET_GROUP_INFO_FIXED - 1u);
	{
		uint8_t bad[RR_NET_GROUP_INFO_MAX + 1u];
		size_t gn = n;

		memcpy(bad, body, gn);
		bad[gn] = 0;
		check("group_info", "trailing_byte", group_info_ok(bad, gn + 1u), bad, gn + 1u);
		bad[42] = 1;
		check("group_info", "reserved", group_info_ok(bad, gn), bad, gn);
		bad[42] = 0;
		bad[36] = RR_NET_GROUP_HOSTED | RR_NET_GROUP_TRANSFER;
		check("group_info", "transfer_flag", group_info_ok(bad, gn), bad, gn);
		bad[36] = 0x20;
		check("group_info", "unknown_flags", group_info_ok(bad, gn), bad, gn);
		bad[36] = body[36];
		bad[37] = 17;
		check("group_info", "members_above_max", group_info_ok(bad, gn), bad, gn);
		bad[37] = 4;
		check("group_info", "members_above_rows", group_info_ok(bad, gn), bad, gn);
		bad[37] = 2;
		check("group_info", "members_below_rows", group_info_ok(bad, gn), bad, gn);
		bad[37] = body[37];
		bad[38] = 9;
		check("group_info", "tags_above_max", group_info_ok(bad, gn), bad, gn);
		bad[38] = body[38];
		bad[39] = 65;
		check("group_info", "zone_above_max", group_info_ok(bad, gn), bad, gn);
		bad[39] = body[39];
		rr_put_le16(bad + 40, 256);
		check("group_info", "name_above_max", group_info_ok(bad, gn), bad, gn);
		rr_put_le16(bad + 40, 0xFFFF);
		check("group_info", "name_past_end", group_info_ok(bad, gn), bad, gn);
		memcpy(bad, body, gn);
		/* name "g1" (44), zone "z" (46), first tag length at 47 */
		bad[47] = 0;
		check("group_info", "tag_empty", group_info_ok(bad, gn), bad, gn);
		bad[47] = 33;
		check("group_info", "tag_above_max", group_info_ok(bad, gn), bad, gn);
		bad[47] = 1;
		/* first row at 52: flags 56, state 57, host length 68 */
		bad[56] = (uint8_t) (body[56] | RR_NET_NODE_FOUNDED);
		check("group_info", "row_founded", group_info_ok(bad, gn), bad, gn);
		bad[56] = (uint8_t) (body[56] | RR_NET_NODE_GROUP_NOT_OPEN);
		check("group_info", "row_group_not_open", group_info_ok(bad, gn), bad, gn);
		bad[56] = (uint8_t) (RR_NET_NODE_GROUP_NOT_OPEN << 1);
		check("group_info", "row_unknown_flags", group_info_ok(bad, gn), bad, gn);
		bad[56] = body[56];
		bad[57] = 3;
		check("group_info", "row_state", group_info_ok(bad, gn), bad, gn);
		bad[57] = 254;
		check("group_info", "row_state_254", group_info_ok(bad, gn), bad, gn);
		bad[57] = body[57];
		bad[68] = 254;
		check("group_info", "row_host_above_max", group_info_ok(bad, gn), bad, gn);
		bad[68] = 200;
		check("group_info", "row_host_past_end", group_info_ok(bad, gn), bad, gn);
	}

	/* group_info_end: request 48, 3 groups, index 3 (past the end), applied 9 */
	memset(&gi, 0, sizeof(gi));
	gi.request_id = 48u;
	gi.count = 3u;
	gi.index = 3u;
	gi.cluster_applied = 9u;
	if (rr_net_group_info_encode(&gi, body, &n) != RR_OK) {
		return 1;
	}
	frame("group_info_end", RR_NET_FRAME_GROUP_INFO, body, n);
	check("group_info", "end", group_info_ok(body, n), body, n);

	/* health: request 0x80000001 */
	rr_net_health_encode(0x80000001u, body);
	frame("health", RR_NET_FRAME_HEALTH, body, RR_NET_HEALTH_BYTES);

	/* health_ok: request 47, degraded, reasons 0x80000003 */
	rr_net_health_ok_t ho = {47u, RR_NET_HEALTH_STATE_DEGRADED, 0x80000003u};
	if (rr_net_health_ok_encode(&ho, body) != RR_OK) {
		return 1;
	}
	frame("health_ok", RR_NET_FRAME_HEALTH_OK, body, RR_NET_HEALTH_OK_BYTES);
	check("health_ok", "valid", health_ok_ok(body, RR_NET_HEALTH_OK_BYTES), body, RR_NET_HEALTH_OK_BYTES);
	check("health_ok", "short", health_ok_ok(body, RR_NET_HEALTH_OK_BYTES - 1u), body, RR_NET_HEALTH_OK_BYTES - 1u);
	{
		uint8_t bad[RR_NET_HEALTH_OK_BYTES + 1u];

		memcpy(bad, body, RR_NET_HEALTH_OK_BYTES);
		bad[RR_NET_HEALTH_OK_BYTES] = 0;
		check("health_ok", "long", health_ok_ok(bad, sizeof(bad)), bad, sizeof(bad));
		bad[4] = 3;
		check("health_ok", "state_3", health_ok_ok(bad, RR_NET_HEALTH_OK_BYTES), bad, RR_NET_HEALTH_OK_BYTES);
		bad[4] = RR_NET_NODE_STATE_UNKNOWN;
		check("health_ok", "state_255", health_ok_ok(bad, RR_NET_HEALTH_OK_BYTES), bad, RR_NET_HEALTH_OK_BYTES);
		bad[4] = RR_NET_HEALTH_STATE_UNHEALTHY;
		check("health_ok", "unhealthy", health_ok_ok(bad, RR_NET_HEALTH_OK_BYTES), bad, RR_NET_HEALTH_OK_BYTES);
		for (int i = 5; i < 8; i++) {
			char name[16];

			bad[i] = 1;
			snprintf(name, sizeof(name), "reserved_%d", i);
			check("health_ok", name, health_ok_ok(bad, RR_NET_HEALTH_OK_BYTES), bad, RR_NET_HEALTH_OK_BYTES);
			bad[i] = 0;
		}
	}

	/* node_list: request 0x80000002 */
	rr_net_node_list_encode(0x80000002u, body);
	frame("node_list", RR_NET_FRAME_NODE_LIST, body, RR_NET_NODE_LIST_BYTES);

	/* node_list_ok: request 47, settings max_frame_bytes 1048577, max_inflight_appends 1024,
	 * min_voters 5, max_groups 256; rows: node 5 voting answering, ok, port 7443, age 0, host "n1";
	 * node 0x80000002 voting, leader of the cluster group, read-only, degraded, port 0x8001, reasons
	 * 0x80000003, age 1500, host "n2.example"; node 9, learner, no report, port 1, host "::1" */
	static rr_net_node_list_ok_t nl;
	memset(&nl, 0, sizeof(nl));
	nl.request_id = 47u;
	nl.settings.max_frame_bytes = 1048577u;
	nl.settings.max_inflight_appends = 1024u;
	nl.settings.min_voters = 5u;
	nl.settings.max_groups = 256u;
	nl.count = 3u;
	nl.rows[0] = (rr_net_node_row_t) {5, RR_NET_NODE_VOTING | RR_NET_NODE_SELF, RR_NET_HEALTH_STATE_OK, 7443u, 0u,
	                                  0u, "n1"};
	nl.rows[1] = (rr_net_node_row_t) {(int32_t) 0x80000002u,
	                                  RR_NET_NODE_VOTING | RR_NET_NODE_LEADER | RR_NET_NODE_READ_ONLY,
	                                  RR_NET_HEALTH_STATE_DEGRADED, 0x8001u, 0x80000003u, 1500u, "n2.example"};
	nl.rows[2] = (rr_net_node_row_t) {9, 0, RR_NET_NODE_STATE_UNKNOWN, 1u, 0u, RR_NET_NODE_AGE_NONE, "::1"};
	if (rr_net_node_list_ok_encode(&nl, body, &n) != RR_OK) {
		return 1;
	}
	frame("node_list_ok", RR_NET_FRAME_NODE_LIST_OK, body, n);
	check("node_list_ok", "valid", node_list_ok_ok(body, n), body, n);
	check("node_list_ok", "short", node_list_ok_ok(body, n - 1u), body, n - 1u);
	check("node_list_ok", "below_fixed",
	      node_list_ok_ok(body, RR_NET_NODE_LIST_OK_FIXED + RR_NET_SETTINGS_BYTES - 1u), body,
	      RR_NET_NODE_LIST_OK_FIXED + RR_NET_SETTINGS_BYTES - 1u);
	check("node_list_ok", "fixed_only", node_list_ok_ok(body, RR_NET_NODE_LIST_OK_FIXED + RR_NET_SETTINGS_BYTES),
	      body, RR_NET_NODE_LIST_OK_FIXED + RR_NET_SETTINGS_BYTES);
	{
		uint8_t bad[4096];
		size_t ln = n;
		/* settings block at 8: count, then entries at 9, 19, 29, 39 (key 2, value 8); first row at 49:
		 * flags 53, state 54, host length 65 */
		uint8_t tmp[RR_NET_SETTING_ENTRY_BYTES];

		memcpy(bad, body, ln);
		bad[ln] = 0;
		check("node_list_ok", "trailing_byte", node_list_ok_ok(bad, ln + 1u), bad, ln + 1u);
		rr_put_le32(bad + 4, 17u);
		check("node_list_ok", "count_above_max", node_list_ok_ok(bad, ln), bad, ln);
		rr_put_le32(bad + 4, 4u);
		check("node_list_ok", "count_above_rows", node_list_ok_ok(bad, ln), bad, ln);
		rr_put_le32(bad + 4, 2u);
		check("node_list_ok", "count_below_rows", node_list_ok_ok(bad, ln), bad, ln);
		rr_put_le32(bad + 4, 3u);
		bad[8] = 3;
		check("node_list_ok", "settings_count_3", node_list_ok_ok(bad, ln), bad, ln);
		bad[8] = 5;
		check("node_list_ok", "settings_count_5", node_list_ok_ok(bad, ln), bad, ln);
		bad[8] = 4;
		rr_put_le16(bad + 9, 5u);
		check("node_list_ok", "settings_unknown_key", node_list_ok_ok(bad, ln), bad, ln);
		rr_put_le16(bad + 9, 0u);
		check("node_list_ok", "settings_key_zero", node_list_ok_ok(bad, ln), bad, ln);
		rr_put_le16(bad + 9, RR_NET_SETTING_MAX_INFLIGHT_APPENDS);
		check("node_list_ok", "settings_repeated_key", node_list_ok_ok(bad, ln), bad, ln);
		memcpy(bad, body, ln);
		memcpy(tmp, bad + 9, sizeof(tmp));
		memcpy(bad + 9, bad + 19, sizeof(tmp));
		memcpy(bad + 19, tmp, sizeof(tmp));
		check("node_list_ok", "settings_reordered", node_list_ok_ok(bad, ln), bad, ln);
		memcpy(bad, body, ln);
		rr_put_le64(bad + 11, RR_NET_MAX_FRAME_BYTES_MIN - 1u);
		check("node_list_ok", "settings_below_min", node_list_ok_ok(bad, ln), bad, ln);
		rr_put_le64(bad + 11, RR_NET_MAX_FRAME_BYTES_MAX + 1u);
		check("node_list_ok", "settings_above_max", node_list_ok_ok(bad, ln), bad, ln);
		memcpy(bad, body, ln);
		rr_put_le64(bad + 31, RR_NET_MIN_VOTERS_MIN - 1u);
		check("node_list_ok", "settings_min_voters_below_min", node_list_ok_ok(bad, ln), bad, ln);
		rr_put_le64(bad + 31, RR_NET_MIN_VOTERS_MAX + 1u);
		check("node_list_ok", "settings_min_voters_above_max", node_list_ok_ok(bad, ln), bad, ln);
		memcpy(bad, body, ln);
		rr_put_le64(bad + 41, 0x8000000000000010ull);
		check("node_list_ok", "settings_top_bit", node_list_ok_ok(bad, ln), bad, ln);
		memcpy(bad, body, ln);
		bad[53] = (uint8_t) (body[53] | RR_NET_NODE_FOUNDED);
		check("node_list_ok", "row_founded", node_list_ok_ok(bad, ln), bad, ln);
		/* The GROUP_INFO row flag is refused here. */
		bad[53] = (uint8_t) (body[53] | RR_NET_NODE_GROUP_NOT_OPEN);
		check("node_list_ok", "row_group_not_open", node_list_ok_ok(bad, ln), bad, ln);
		bad[53] = (uint8_t) (RR_NET_NODE_GROUP_NOT_OPEN << 1);
		check("node_list_ok", "row_unknown_flags", node_list_ok_ok(bad, ln), bad, ln);
		bad[53] = body[53];
		bad[54] = 3;
		check("node_list_ok", "row_state", node_list_ok_ok(bad, ln), bad, ln);
		bad[54] = 254;
		check("node_list_ok", "row_state_254", node_list_ok_ok(bad, ln), bad, ln);
		bad[54] = body[54];
		bad[65] = 254;
		check("node_list_ok", "row_host_above_max", node_list_ok_ok(bad, ln), bad, ln);
		bad[65] = 200;
		check("node_list_ok", "row_host_past_end", node_list_ok_ok(bad, ln), bad, ln);
	}

	/* node_list_ok_empty: request 48, default settings, no rows */
	memset(&nl, 0, sizeof(nl));
	nl.request_id = 48u;
	rr_net_settings_default(&nl.settings);
	if (rr_net_node_list_ok_encode(&nl, body, &n) != RR_OK) {
		return 1;
	}
	frame("node_list_ok_empty", RR_NET_FRAME_NODE_LIST_OK, body, n);
	check("node_list_ok", "empty", node_list_ok_ok(body, n), body, n);

	/* found_prepare: request 47, 3 voters of 4 nodes, settings max_frame_bytes 1048577,
	 * max_inflight_appends 1024, min_voters 2, max_groups 256; nodes n1.example:7443,
	 * n2.example:0x8001, ::1:1, a_b-c.d:65535. found_commit: request 48 and the C digest of that
	 * prepare body. found_abort: request 0x80000001. found_ok: request 0x80000002. */
	static rr_net_found_prepare_t fp;
	memset(&fp, 0, sizeof(fp));
	fp.request_id = 47u;
	fp.voters = 3u;
	fp.count = 4u;
	fp.settings.max_frame_bytes = 1048577u;
	fp.settings.max_inflight_appends = 1024u;
	fp.settings.min_voters = 2u;
	fp.settings.max_groups = 256u;
	fp.nodes[0].port = 7443u;
	strcpy(fp.nodes[0].host, "n1.example");
	fp.nodes[1].port = 0x8001u;
	strcpy(fp.nodes[1].host, "n2.example");
	fp.nodes[2].port = 1u;
	strcpy(fp.nodes[2].host, "::1");
	fp.nodes[3].port = 65535u;
	strcpy(fp.nodes[3].host, "a_b-c.d");
	if (rr_net_found_prepare_encode(&fp, body, &n) != RR_OK) {
		return 1;
	}
	frame("found_prepare", RR_NET_FRAME_FOUND_PREPARE, body, n);
	rr_net_found_commit_encode(48u, rr_net_found_digest(body, n), body);
	frame("found_commit", RR_NET_FRAME_FOUND_COMMIT, body, RR_NET_FOUND_COMMIT_BYTES);
	rr_net_found_id_encode(0x80000001u, body);
	frame("found_abort", RR_NET_FRAME_FOUND_ABORT, body, RR_NET_FOUND_ID_BYTES);
	rr_net_found_id_encode(0x80000002u, body);
	frame("found_ok", RR_NET_FRAME_FOUND_OK, body, RR_NET_FOUND_ID_BYTES);
	check("found_ok", "valid", found_ok_ok(body, RR_NET_FOUND_ID_BYTES), body, RR_NET_FOUND_ID_BYTES);
	check("found_ok", "short", found_ok_ok(body, RR_NET_FOUND_ID_BYTES - 1u), body, RR_NET_FOUND_ID_BYTES - 1u);
	body[RR_NET_FOUND_ID_BYTES] = 0;
	check("found_ok", "long", found_ok_ok(body, RR_NET_FOUND_ID_BYTES + 1u), body, RR_NET_FOUND_ID_BYTES + 1u);

	/* member_add: request 49, read-only, ::1:65535. member_add_voter: request 0x80000003, no flag,
	 * every host character, port 1. member_promote: request 50, n1.example:7443. member_remove:
	 * request 51, n2.example:0x8001. member_ok: request 0x80000004, node id 0x7FFFFFFF. */
	static rr_net_member_add_t ma;
	memset(&ma, 0, sizeof(ma));
	ma.request_id = 49u;
	ma.port = 65535u;
	ma.flags = RR_NET_MEMBER_READ_ONLY;
	strcpy(ma.host, "::1");
	if (rr_net_member_add_encode(&ma, body, &n) != RR_OK) {
		return 1;
	}
	frame("member_add", RR_NET_FRAME_MEMBER_ADD, body, n);
	memset(&ma, 0, sizeof(ma));
	ma.request_id = 0x80000003u;
	ma.port = 1u;
	strcpy(ma.host, "aZ09.-:_");
	if (rr_net_member_add_encode(&ma, body, &n) != RR_OK) {
		return 1;
	}
	frame("member_add_voter", RR_NET_FRAME_MEMBER_ADD, body, n);
	static rr_net_member_change_t mc;
	memset(&mc, 0, sizeof(mc));
	mc.request_id = 50u;
	mc.port = 7443u;
	strcpy(mc.host, "n1.example");
	if (rr_net_member_change_encode(&mc, body, &n) != RR_OK) {
		return 1;
	}
	frame("member_promote", RR_NET_FRAME_MEMBER_PROMOTE, body, n);
	mc.request_id = 51u;
	mc.port = 0x8001u;
	strcpy(mc.host, "n2.example");
	if (rr_net_member_change_encode(&mc, body, &n) != RR_OK) {
		return 1;
	}
	frame("member_remove", RR_NET_FRAME_MEMBER_REMOVE, body, n);
	rr_net_member_ok_encode(0x80000004u, 0x7FFFFFFF, body);
	frame("member_ok", RR_NET_FRAME_MEMBER_OK, body, RR_NET_MEMBER_OK_BYTES);
	check("member_ok", "valid", member_ok_ok(body, RR_NET_MEMBER_OK_BYTES), body, RR_NET_MEMBER_OK_BYTES);
	check("member_ok", "short", member_ok_ok(body, RR_NET_MEMBER_OK_BYTES - 1u), body,
	      RR_NET_MEMBER_OK_BYTES - 1u);
	body[RR_NET_MEMBER_OK_BYTES] = 0;
	check("member_ok", "long", member_ok_ok(body, RR_NET_MEMBER_OK_BYTES + 1u), body, RR_NET_MEMBER_OK_BYTES + 1u);
	rr_net_member_ok_encode(52u, 1, body);
	check("member_ok", "id_one", member_ok_ok(body, RR_NET_MEMBER_OK_BYTES), body, RR_NET_MEMBER_OK_BYTES);
	rr_put_le32(body + 4, 0u);
	check("member_ok", "id_zero", member_ok_ok(body, RR_NET_MEMBER_OK_BYTES), body, RR_NET_MEMBER_OK_BYTES);
	rr_put_le32(body + 4, 0x80000000u);
	check("member_ok", "id_top_bit", member_ok_ok(body, RR_NET_MEMBER_OK_BYTES), body, RR_NET_MEMBER_OK_BYTES);
	rr_put_le32(body + 4, 0xFFFFFFFFu);
	check("member_ok", "id_minus_one", member_ok_ok(body, RR_NET_MEMBER_OK_BYTES), body, RR_NET_MEMBER_OK_BYTES);

	/* leader_transfer: request 55, group g1, target ::1:65535. leader_transfer_pick: request
	 * 0x80000007, group cluster, no target. leader_transfer_ok: request 0x80000008, node id
	 * 0x7FFFFFFF, term 0x8000000000000009. */
	static rr_net_leader_transfer_t lt;
	memset(&lt, 0, sizeof(lt));
	lt.request_id = 55u;
	lt.port = 65535u;
	strcpy(lt.host, "::1");
	strcpy(lt.group, "g1");
	if (rr_net_leader_transfer_encode(&lt, body, &n) != RR_OK) {
		return 1;
	}
	frame("leader_transfer", RR_NET_FRAME_LEADER_TRANSFER, body, n);
	memset(&lt, 0, sizeof(lt));
	lt.request_id = 0x80000007u;
	strcpy(lt.group, "cluster");
	if (rr_net_leader_transfer_encode(&lt, body, &n) != RR_OK) {
		return 1;
	}
	frame("leader_transfer_pick", RR_NET_FRAME_LEADER_TRANSFER, body, n);
	rr_net_leader_transfer_ok_t lo = {.request_id = 0x80000008u, .node_id = 0x7FFFFFFF,
	                                  .term = 0x8000000000000009ull};
	rr_net_leader_transfer_ok_encode(&lo, body);
	frame("leader_transfer_ok", RR_NET_FRAME_LEADER_TRANSFER_OK, body, RR_NET_LEADER_TRANSFER_OK_BYTES);
	check("leader_transfer_ok", "valid", leader_transfer_ok_ok(body, RR_NET_LEADER_TRANSFER_OK_BYTES), body,
	      RR_NET_LEADER_TRANSFER_OK_BYTES);
	check("leader_transfer_ok", "short", leader_transfer_ok_ok(body, RR_NET_LEADER_TRANSFER_OK_BYTES - 1u),
	      body, RR_NET_LEADER_TRANSFER_OK_BYTES - 1u);
	body[RR_NET_LEADER_TRANSFER_OK_BYTES] = 0;
	check("leader_transfer_ok", "long", leader_transfer_ok_ok(body, RR_NET_LEADER_TRANSFER_OK_BYTES + 1u),
	      body, RR_NET_LEADER_TRANSFER_OK_BYTES + 1u);
	rr_put_le32(body + 4, 0u);
	check("leader_transfer_ok", "id_zero", leader_transfer_ok_ok(body, RR_NET_LEADER_TRANSFER_OK_BYTES), body,
	      RR_NET_LEADER_TRANSFER_OK_BYTES);
	rr_put_le32(body + 4, 0x80000000u);
	check("leader_transfer_ok", "id_top_bit", leader_transfer_ok_ok(body, RR_NET_LEADER_TRANSFER_OK_BYTES),
	      body, RR_NET_LEADER_TRANSFER_OK_BYTES);
	rr_put_le32(body + 4, 1u);
	check("leader_transfer_ok", "id_one", leader_transfer_ok_ok(body, RR_NET_LEADER_TRANSFER_OK_BYTES), body,
	      RR_NET_LEADER_TRANSFER_OK_BYTES);

	/* setting_set: request 53, max_frame_bytes 0x8000000000000001 (no range check in the codec).
	 * setting_set_min_voters: request 0x80000005, min_voters 5. setting_ok: request 54, restart.
	 * setting_ok_now: request 0x80000006, no flag. */
	rr_net_setting_set_encode(53u, RR_NET_SETTING_MAX_FRAME_BYTES, 0x8000000000000001ull, body);
	frame("setting_set", RR_NET_FRAME_SETTING_SET, body, RR_NET_SETTING_SET_BYTES);
	rr_net_setting_set_encode(0x80000005u, RR_NET_SETTING_MIN_VOTERS, 5u, body);
	frame("setting_set_min_voters", RR_NET_FRAME_SETTING_SET, body, RR_NET_SETTING_SET_BYTES);
	rr_net_setting_ok_encode(0x80000006u, 0, body);
	frame("setting_ok_now", RR_NET_FRAME_SETTING_OK, body, RR_NET_SETTING_OK_BYTES);
	check("setting_ok", "no_flag", setting_ok_ok(body, RR_NET_SETTING_OK_BYTES), body, RR_NET_SETTING_OK_BYTES);
	rr_net_setting_ok_encode(54u, RR_NET_SETTING_OK_RESTART, body);
	frame("setting_ok", RR_NET_FRAME_SETTING_OK, body, RR_NET_SETTING_OK_BYTES);
	check("setting_ok", "restart", setting_ok_ok(body, RR_NET_SETTING_OK_BYTES), body, RR_NET_SETTING_OK_BYTES);
	check("setting_ok", "short", setting_ok_ok(body, RR_NET_SETTING_OK_BYTES - 1u), body,
	      RR_NET_SETTING_OK_BYTES - 1u);
	body[RR_NET_SETTING_OK_BYTES] = 0;
	check("setting_ok", "long", setting_ok_ok(body, RR_NET_SETTING_OK_BYTES + 1u), body,
	      RR_NET_SETTING_OK_BYTES + 1u);
	body[4] = 2u;
	check("setting_ok", "flag_2", setting_ok_ok(body, RR_NET_SETTING_OK_BYTES), body, RR_NET_SETTING_OK_BYTES);
	body[4] = 0x80u;
	check("setting_ok", "flag_top", setting_ok_ok(body, RR_NET_SETTING_OK_BYTES), body, RR_NET_SETTING_OK_BYTES);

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
	header(1, 13, 0, 0, 0);
	header(1, 15, 0, 0, 0);
	header(1, 77, 0, 0, 0);
	header(1, 255, 0, 0, 0);
	/* 23 is retired, but the C decoder still takes it: it checks the range only. */
	header(1, 23, 0, 0, 0);
	/* Node frames: the C decoder takes them, a client refuses them. */
	header(1, RR_NET_FRAME_HELLO, 0, 0, 8);
	header(1, RR_NET_FRAME_CONSENSUS, 0, 5, 100);

	return 0;
}
