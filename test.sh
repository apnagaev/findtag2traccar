#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
bash build.sh
cp="lib/findtag.jar:lib/kotlin.jar:lib/json.jar:bridge.jar"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
java -m jdk.compiler/com.sun.tools.javac.Main -proc:none -cp "$cp" -d "$tmp" tests/*.java
keytool -genkeypair -alias localhost -keyalg RSA -keysize 2048 -validity 2 \
  -storetype PKCS12 -keystore "$tmp/test.p12" -storepass testing \
  -dname "CN=localhost" -ext "SAN=ip:127.0.0.1"
java -cp "$cp:$tmp" biz.nagaev.tagbridge.TransferTest "$tmp/test.p12"
timeout 20 java -cp "$cp:$tmp" biz.nagaev.tagbridge.CloudFixture
if [ -n "${FT_TEST_PG_FILE:-}" ]; then
  timeout 45 java -cp "$cp:$tmp:lib/postgresql.jar" biz.nagaev.tagbridge.PgFixture "$FT_TEST_PG_FILE"
fi
