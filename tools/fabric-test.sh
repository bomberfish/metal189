#!/bin/zsh
# Runs a scene script in the Fabric dev client: tools/fabric-test.sh SCENE NAME [key=value ...]
# Captures go to captures/fabric/NAME/, the log to captures/fabric/NAME/client.log.
set -e
ROOT=${0:A:h:h}
SCENE=${1:A}
NAME=$2
shift 2
OUT=$ROOT/captures/fabric/$NAME
mkdir -p $OUT
PROPS="test=$SCENE,captureDir=$OUT"
for kv in "$@"; do PROPS="$PROPS,$kv"; done
cd $ROOT/fabric
JAVA_HOME=${JAVA_HOME:-/Library/Java/JavaVirtualMachines/temurin-25.jdk/Contents/Home} \
  ./gradlew runClient --console=plain -Pm189="$PROPS" > $OUT/client.log 2>&1 || true
grep -E "metal189 test: (fps|captured)|Exception|ERROR|rejected|Caused by" $OUT/client.log | head -40
