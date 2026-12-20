#!/bin/sh
set -eu
cd "$(dirname "$0")"
sha256sum -c checksums.txt
mkdir -p out
java -m jdk.compiler/com.sun.tools.javac.Main -encoding UTF-8 -proc:none -cp 'lib/findtag.jar:lib/kotlin.jar:lib/json.jar' -d out $(find src -name '*.java' -print)
java -m jdk.jartool/sun.tools.jar.Main cf bridge.jar -C out .
