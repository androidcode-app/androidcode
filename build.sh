#!/bin/sh
set -e
here=$(cd "$(dirname "$0")" && pwd)
cd "$here"
: "${JAVA_HOME:=/usr/lib/jvm/java-17-openjdk}"
export JAVA_HOME
if [ ! -f local.properties ]; then
    sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
    echo "sdk.dir=$sdk" > local.properties
fi
[ -f app/src/main/jniLibs/arm64-v8a/libldmusl.so ] || engine/fetch-runtime.sh
if [ -z "$ANDROIDCODE_KEY_PASSWORD" ] && [ -f keys/androidcode.pass ]; then
    ANDROIDCODE_KEY_PASSWORD=$(cat keys/androidcode.pass)
    export ANDROIDCODE_KEY_PASSWORD
fi
if [ ! -f keys/androidcode.jks ]; then
    mkdir -p keys
    "$JAVA_HOME/bin/keytool" -genkeypair -keystore keys/androidcode.jks -alias androidcode -storepass androidcode \
        -keypass androidcode -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=AndroidCode"
fi
./gradlew -q :app:assembleRelease
version=$(grep -o 'versionName = "[^"]*"' app/build.gradle.kts | cut -d'"' -f2)
mkdir -p out
cp app/build/outputs/apk/release/app-release.apk "out/AndroidCode-$version.apk"
echo "$here/out/AndroidCode-$version.apk"
