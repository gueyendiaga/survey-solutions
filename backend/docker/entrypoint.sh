#!/bin/sh
# Démarrage du backend : importe les certificats d'autorité internes (ex. PKI de l'ANSD) déposés
# dans /certs (*.crt, *.pem) pour que les appels HTTPS vers Survey Solutions HQ soient acceptés.
set -eu

TRUSTSTORE=/tmp/analytics-truststore.jks
CERT_DIR=/certs

if [ -d "$CERT_DIR" ] && [ -n "$(find "$CERT_DIR" -maxdepth 1 -type f \( -name '*.crt' -o -name '*.pem' \) 2>/dev/null)" ]; then
  cp "$JAVA_HOME/lib/security/cacerts" "$TRUSTSTORE"
  for cert in "$CERT_DIR"/*.crt "$CERT_DIR"/*.pem; do
    [ -f "$cert" ] || continue
    alias=$(basename "$cert" | sed 's/\.[^.]*$//')
    keytool -importcert -noprompt -keystore "$TRUSTSTORE" -storepass changeit \
      -alias "custom-$alias" -file "$cert" >/dev/null
    echo "Certificat d'autorité importé : $alias"
  done
  JAVA_OPTS="${JAVA_OPTS:-} -Djavax.net.ssl.trustStore=$TRUSTSTORE -Djavax.net.ssl.trustStorePassword=changeit"
fi

# shellcheck disable=SC2086
exec java ${JAVA_OPTS:-} -jar /app/app.jar
