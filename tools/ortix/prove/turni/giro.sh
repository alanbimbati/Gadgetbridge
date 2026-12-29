#!/bin/bash
# Suite intera, poi APK firmato da un commit pulito.
export JAVA_HOME=$HOME/Android/jdk-21; W=$HOME/.cache/ortix-sw; t0=$SECONDS; J=-Dorg.gradle.jvmargs="-Xmx3g -Dfile.encoding=UTF-8"
./gradlew --no-daemon --offline --max-workers=4 --console=plain "$J" :app:testAstroDebugUnitTest --continue > $W/t.log 2>&1; r=$?; echo "suite $r dopo $((SECONDS-t0)) s"; [ $r = 0 ] || exit 1
tools/ortix/rilascia.sh --no-daemon --offline "$J" > $W/r.log 2>&1; r=$?; echo "release $r dopo $((SECONDS-t0)) s"; tail -2 $W/r.log; exit $r
