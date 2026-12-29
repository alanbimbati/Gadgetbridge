#!/bin/bash
# APK astro firmato con la chiave di sempre. La password passa solo da file, mai a video.
set -e
export JAVA_HOME=${JAVA_HOME_ORTIX:-$HOME/Android/jdk-21}
BT=$(ls -d "$HOME"/Android/Sdk/build-tools/* | sort -V | tail -1); K=$HOME/.android-keys/astrobridge-release
./gradlew --max-workers=4 --console=plain :app:assembleAstroRelease "$@"
O=app/build/outputs/apk/astro/release; F=$O/OrtixSmartwatch-release.apk
"$BT/zipalign" -f -P 16 4 $O/app-astro-release-unsigned.apk $O/allineato.apk
"$BT/apksigner" sign --ks "$K.jks" --ks-pass "file:$K.pass" --out $F $O/allineato.apk; rm $O/allineato.apk
"$BT/apksigner" verify --print-certs $F | grep SHA-256 | head -1
sha256sum $F
