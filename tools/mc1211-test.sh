#!/bin/zsh
# Runs a scene script in the 1.21.1 dev client: tools/mc1211-test.sh LOADER SCENE NAME [key=value ...]
# LOADER: neoforge or fabric. Captures go to captures/mc1211/LOADER/NAME/, the log to client.log there.
set -e
ROOT=${0:A:h:h}
LOADER=$1
SCENE=${2:A}
NAME=$3
shift 3
OUT=$ROOT/captures/mc1211/$LOADER/$NAME
mkdir -p $OUT
PROPS="test=$SCENE,captureDir=$OUT"
# the client opens on a display without the person's game and never takes focus (METAL189_TEST_SCREEN
# overrides the display: x,y,w,h in global points)
TW=$ROOT/tools/testwindow
if [[ ! -f $TW/build/testwindow.dylib || $TW/testwindow.m -nt $TW/build/testwindow.dylib ]]; then
  mkdir -p $TW/build && clang -dynamiclib -fobjc-arc -framework AppKit -o $TW/build/testwindow.dylib $TW/testwindow.m
fi
SCREEN=${METAL189_TEST_SCREEN:-$(swift $ROOT/tools/other-display.swift 2>/dev/null)}
for kv in "$@"; do PROPS="$PROPS,$kv"; done
cd $ROOT/mc1211
RUN=$LOADER/run
# test clients are muted, skip first-start screens and never pause when in the background
mkdir -p $RUN
touch $RUN/options.txt
for kv in onboardAccessibility:false joinedFirstServer:true tutorialStep:none narrator:0 soundCategory_master:0.0 pauseOnLostFocus:false; do
  if grep -q "^${kv%%:*}:" $RUN/options.txt; then sed -i '' "s/^${kv%%:*}:.*/$kv/" $RUN/options.txt; else echo $kv >> $RUN/options.txt; fi
done
JAVA_HOME=${JAVA_HOME:-/Library/Java/JavaVirtualMachines/temurin-25.jdk/Contents/Home} \
  ./gradlew :${LOADER}:runClient --console=plain -Pm189="$PROPS" -Pm189inject="$TW/build/testwindow.dylib" -Pm189screen="$SCREEN" > $OUT/client.log 2>&1 || true
grep -E "metal189 test: (fps|captured)|Exception|ERROR|rejected|Caused by" $OUT/client.log | head -40
