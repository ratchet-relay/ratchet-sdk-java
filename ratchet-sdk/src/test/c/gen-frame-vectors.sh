#!/bin/sh
# Builds frame_vectors.c against the server's codecs and writes the vectors the Java tests read.
# Usage: src/test/c/gen-frame-vectors.sh [server repo, default: ratchet-server next to this repo] [output]
# The output defaults to the committed vectors; CI writes elsewhere and compares.
# The server must be built first (its build/ folder holds the libraries).
set -eu
here=$(cd "$(dirname "$0")" && pwd)
sdk=$(cd "$here/../../.." && pwd)
server=$(cd "${1:-$sdk/../../ratchet-server}" && pwd)
out="${2:-$sdk/src/test/resources/com/ratchetrelay/client/internal/protocol/frame-vectors.txt}"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

cc -std=c11 -Wall -Wextra -Werror -I"$server/include" -o "$tmp/frame_vectors" "$here/frame_vectors.c" \
	"$server/build/src/net/librr_net.a" "$server/build/src/format/librr_format.a" \
	"$server/build/src/core/librr_core.a" "$server/build/src/platform/librr_platform.a"
mkdir -p "$(dirname "$out")"
"$tmp/frame_vectors" > "$out"
# The two enums of protocol.h: "frametype NAME NUMBER" and "errorcode NAME NUMBER".
sed -n 's/^[[:space:]]*RR_NET_FRAME_\([A-Z0-9_]*\) = \([0-9]*\),\{0,1\}.*/frametype \1 \2/p' \
	"$server/include/ratchet/net/protocol.h" >> "$out"
sed -n 's/^[[:space:]]*RR_NET_ERR_\([A-Z0-9_]*\) = \([0-9]*\),\{0,1\}.*/errorcode \1 \2/p' \
	"$server/include/ratchet/net/protocol.h" >> "$out"
echo "wrote $out"
