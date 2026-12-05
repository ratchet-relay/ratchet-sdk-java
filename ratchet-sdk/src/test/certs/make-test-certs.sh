#!/bin/sh
# Makes the TLS fixtures of the unit tests in src/test/resources/certs. Run it again only to change
# them: the files are kept in the repository. They are test keys, valid for 100 years, and protect
# nothing. Needs openssl 3 or later.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
out="$here/../resources/certs"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$out"
days=36500

ca() { # name
	openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -keyout "$out/$1.key" \
		-out "$out/$1.pem" -subj "/CN=$1" -days $days \
		-addext "basicConstraints=critical,CA:TRUE,pathlen:0" -addext "keyUsage=critical,keyCertSign,cRLSign" 2>/dev/null
}

leaf() { # name ca uri eku
	openssl req -new -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -keyout "$out/$1.key" \
		-out "$tmp/$1.csr" -subj "/CN=$1" 2>/dev/null
	printf 'basicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature\nextendedKeyUsage=%s\nsubjectAltName=URI:%s\n' \
		"$4" "$3" > "$tmp/$1.ext"
	openssl x509 -req -in "$tmp/$1.csr" -CA "$out/$2.pem" -CAkey "$out/$2.key" -out "$out/$1.pem" \
		-days $days -extfile "$tmp/$1.ext" -set_serial "0x$(openssl rand -hex 15)" 2>/dev/null
}

ca nodes-ca
ca clients-ca
ca other-ca
# What rr_certgen node makes.
leaf node nodes-ca "spiffe://example.org/node/127.0.0.1:7443" serverAuth,clientAuth
# A server certificate outside /node/: the default identity check refuses it.
leaf not-node nodes-ca "spiffe://example.org/service/rogue" serverAuth,clientAuth
# A node of another trust domain: a pattern with the domain refuses it.
leaf other-domain-node nodes-ca "spiffe://other.org/node/127.0.0.1:7443" serverAuth,clientAuth
# A node signed by a CA the client does not trust.
leaf untrusted-node other-ca "spiffe://example.org/node/127.0.0.1:7443" serverAuth,clientAuth
# What rr_certgen makes for a client.
leaf client clients-ca "spiffe://example.org/sdk/test" clientAuth

# Key formats the client refuses.
openssl ec -in "$out/client.key" -out "$out/client-sec1.key" 2>/dev/null
openssl pkcs8 -topk8 -in "$out/client.key" -out "$out/client-encrypted.key" -passout pass:secret 2>/dev/null

rm -f "$out"/*.srl "$out/nodes-ca.key" "$out/clients-ca.key" "$out/other-ca.key"
echo "wrote $out"
