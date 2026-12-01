set -eu

if [ -s /app-trust/cacerts ] && [ -s /client-system-tls/ca.crt ] &&
   [ -s /client-system-tls/server.crt ] && [ -s /client-system-tls/server.key ] &&
   openssl x509 -in /client-system-tls/ca.crt -noout -checkend 86400 &&
   openssl x509 -in /client-system-tls/server.crt -noout -checkend 86400; then
    exit 0
fi

umask 077
cd "$(mktemp -d)"

openssl req -new -x509 -newkey rsa:2048 -nodes -sha256 -days 365 \
    -subj '/CN=Snowman local DC CA' -addext 'basicConstraints=critical,CA:TRUE,pathlen:0' \
    -addext 'keyUsage=critical,keyCertSign,cRLSign' -keyout ca.key -out ca.crt
openssl req -new -newkey rsa:2048 -nodes -sha256 -subj '/CN=client-system' \
    -keyout server.key -out server.csr
printf '%s\n' 'subjectAltName=DNS:client-system' 'extendedKeyUsage=serverAuth' > server.ext
openssl x509 -req -in server.csr -CA ca.crt -CAkey ca.key -CAcreateserial \
    -sha256 -days 365 -extfile server.ext -out server.crt

cp "$JAVA_HOME/lib/security/cacerts" cacerts
keytool -importcert -noprompt -alias snowman-local-dc-ca -file ca.crt \
    -keystore cacerts -storepass changeit

install -m 0444 ca.crt server.crt /client-system-tls/
install -m 0400 -o 10001 -g 10001 server.key /client-system-tls/
install -m 0444 cacerts /app-trust/
