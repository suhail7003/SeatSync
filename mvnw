#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
JAR="$ROOT/.mvn/wrapper/maven-wrapper.jar"
if [ ! -f "$JAR" ]; then
  URL=https://repo.maven.apache.org/maven2/org/apache/maven/wrapper/maven-wrapper/3.3.2/maven-wrapper-3.3.2.jar
  TMP="$JAR.tmp.$$"
  trap 'rm -f "$TMP"' EXIT HUP INT TERM
  if command -v curl >/dev/null 2>&1; then curl -fsSL "$URL" -o "$TMP"; else wget -q "$URL" -O "$TMP"; fi
  mv "$TMP" "$JAR"
fi
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" "-Dmaven.multiModuleProjectDirectory=$ROOT" -classpath "$JAR" org.apache.maven.wrapper.MavenWrapperMain -f "$ROOT/api/pom.xml" "$@"
