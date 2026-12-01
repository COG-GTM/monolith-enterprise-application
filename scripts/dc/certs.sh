set -eu

umask 077
cd "$(mktemp -d)"

if [ ! -e /iap-private/signer.pem ] && [ ! -e /iap-public/signer.der ]; then
    openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out signer.pem
    openssl pkey -in signer.pem -pubout -outform DER -out signer.der
    install -m 0400 signer.pem /iap-private/
    install -m 0444 signer.der /iap-public/
else
    if ! openssl ec -in /iap-private/signer.pem -check -pubout -outform DER -out signer.der ||
       ! cmp -s signer.der /iap-public/signer.der; then
        echo 'Invalid Compose IAP key pair. Stop Snowman and reset both IAP volumes before recreating it.' >&2
        exit 1
    fi
    key_info=$(openssl pkey -pubin -inform DER -in signer.der -text_pub -noout)
    case "$key_info" in
        *'ASN1 OID: prime256v1'*) ;;
        *) echo 'Compose IAP signing key must use P-256.' >&2; exit 1 ;;
    esac
fi

valid_tls() {
    [ -s "$1/ca.crt" ] && [ -s "$1/server.crt" ] && [ -s "$1/server.key" ] &&
        openssl x509 -in "$1/ca.crt" -noout -checkend 86400 &&
        openssl x509 -in "$1/server.crt" -noout -checkend 86400 &&
        openssl verify -no-CApath -no-CAstore -CAfile "$1/ca.crt" "$1/server.crt" &&
        cert_public_key=$(openssl x509 -in "$1/server.crt" -noout -pubkey) &&
        server_public_key=$(openssl pkey -in "$1/server.key" -passin pass: -pubout) &&
        [ "$cert_public_key" = "$server_public_key" ]
}

valid_truststore() {
    ca_fingerprint=$(openssl x509 -in "$1" -noout -sha256 -fingerprint) &&
        trusted_ca=$(keytool -exportcert -rfc -alias snowman-local-dc-ca \
            -keystore /app-trust/cacerts -storepass changeit) &&
        trusted_fingerprint=$(printf '%s\n' "$trusted_ca" | openssl x509 -noout -sha256 -fingerprint) &&
        [ "$ca_fingerprint" = "$trusted_fingerprint" ]
}

if [ -s /app-trust/cacerts ] && valid_tls /client-system-tls && valid_tls /mysql-tls &&
   cmp -s /client-system-tls/ca.crt /mysql-tls/ca.crt &&
   valid_truststore /client-system-tls/ca.crt; then
    exit 0
fi

openssl req -new -x509 -newkey rsa:2048 -nodes -sha256 -days 365 \
    -subj '/CN=Snowman local DC CA' -addext 'basicConstraints=critical,CA:TRUE,pathlen:0' \
    -addext 'keyUsage=critical,keyCertSign,cRLSign' -keyout ca.key -out ca.crt

issue_server_cert() {
    host=$1
    directory=$2
    owner=$3
    openssl req -new -newkey rsa:2048 -nodes -sha256 -subj "/CN=$host" \
        -keyout server.key -out server.csr
    printf '%s\n' "subjectAltName=DNS:$host" 'extendedKeyUsage=serverAuth' > server.ext
    openssl x509 -req -in server.csr -CA ca.crt -CAkey ca.key -CAcreateserial \
        -sha256 -days 365 -extfile server.ext -out server.crt
    install -m 0444 ca.crt server.crt "$directory/"
    install -m 0400 -o "$owner" -g "$owner" server.key "$directory/"
}

issue_server_cert client-system /client-system-tls 10001
issue_server_cert mysql /mysql-tls 999

cp "$JAVA_HOME/lib/security/cacerts" cacerts
keytool -importcert -noprompt -alias snowman-local-dc-ca -file ca.crt \
    -keystore cacerts -storepass changeit

install -m 0444 cacerts /app-trust/
