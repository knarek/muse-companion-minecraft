#!/bin/bash
# Manual build without Gradle: compiles against the real NeoForge jars of
# an installed server and packages dist/musecompanion-<version>.jar.
#
# Usage: NEOFORGE_LIBS=/path/to/server/libraries ./tools/build-manual.sh
# JAVA_HOME can point at a JDK 21; otherwise javac/jar from PATH are used.
# The standard build is ./gradlew build.
set -eu
cd "$(dirname "$0")/.."

LIBS="${NEOFORGE_LIBS:-}"
if [ -z "$LIBS" ] || [ ! -d "$LIBS" ]; then
    echo "error: NeoForge libraries not found at $LIBS" >&2
    echo "set NEOFORGE_LIBS to the libraries/ folder of a NeoForge 21.1.268 server" >&2
    exit 1
fi
JAVAC="${JAVA_HOME:+$JAVA_HOME/bin/}javac"
JAR="${JAVA_HOME:+$JAVA_HOME/bin/}jar"

VERSION=$(grep '^mod_version=' gradle.properties | cut -d= -f2)
rm -rf build-manual/classes
mkdir -p build-manual/classes dist
CP=$(find "$LIBS" -name '*.jar' | tr '\n' ':')
"$JAVAC" -proc:none -cp "$CP" -d build-manual/classes \
    $(find src/main/java -name '*.java')
python3 - <<'EOF'
import pathlib
props = {}
for line in open('gradle.properties'):
    if '=' in line and not line.startswith('#'):
        k, v = line.strip().split('=', 1)
        props[k] = v
s = open('src/main/templates/META-INF/neoforge.mods.toml').read()
for k, v in props.items():
    s = s.replace('${' + k + '}', v)
out = pathlib.Path('build-manual/classes/META-INF')
out.mkdir(parents=True, exist_ok=True)
(out / 'neoforge.mods.toml').write_text(s)
EOF
cp -r src/main/resources/* build-manual/classes/
"$JAR" --create --file "dist/musecompanion-$VERSION.jar" -C build-manual/classes .
echo "OK: dist/musecompanion-$VERSION.jar"
