#!/usr/bin/env bash
# Standalone, local-only SDK build. Never invokes Gradle, adb, or a device command.
set -euo pipefail
umask 077
here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
repo=$(cd -- "$here/../../.." && pwd)
mode=${1:-}
if [[ $mode != test && $mode != check && $mode != build ]]; then
  echo 'Usage: build.sh test | check | build --qa-apk /absolute/approved-Control-uiQa.apk' >&2
  exit 2
fi
shift
qa_apk=
if [[ $mode == build ]]; then
  [[ $# == 2 && $1 == --qa-apk && -f $2 ]] || { echo 'build requires --qa-apk PATH' >&2; exit 2; }
  qa_apk=$(realpath -- "$2")
elif [[ $# != 0 ]]; then
  echo 'test/check take no arguments' >&2; exit 2
fi
command -v node >/dev/null || { echo 'Installed Node.js required (built-ins only)' >&2; exit 1; }
export JAVA_HOME=${FIXTURE_JDK:-/workspace/android-toolchain/jdk}
sdk=${FIXTURE_SDK:-/workspace/android-toolchain/sdk}
bt="$sdk/build-tools/37.0.0"
android="$sdk/platforms/android-37/android.jar"
[[ -x $JAVA_HOME/bin/javac ]] || { echo 'Installed JDK required' >&2; exit 1; }
mkdir -p "$here/build"
run=$(mktemp -d "$here/build/$mode.XXXXXX")
mkdir "$run/tmp" "$run/classes" "$run/generated" "$run/dex"
export TMPDIR="$run/tmp"
exec > >(tee "$run/command.log") 2>&1
command=("$here/build.sh" "$mode")
if [[ -n $qa_apk ]]; then command+=(--qa-apk "$qa_apk"); fi
# Bash %q preserves each argv boundary, including spaces and control characters.
{ printf '%q ' "${command[@]}"; printf '\n'; } > "$run/build-command.txt"
# All Java temporary files stay inside this owned build directory.
java=("$JAVA_HOME/bin/java" "-Djava.io.tmpdir=$TMPDIR")
javac=("$JAVA_HOME/bin/javac" "-J-Djava.io.tmpdir=$TMPDIR" --release 17 -encoding UTF-8)
jar=("$JAVA_HOME/bin/jar" "-J-Djava.io.tmpdir=$TMPDIR")
src="$here/src/app/smallthingz/control/qa/mcpprovider"
if [[ $mode == test ]]; then
  json=${FIXTURE_JSON_JAR:-}
  if [[ -z $json ]]; then
    candidates=(/home/agent/.gradle/caches/modules-2/files-2.1/org.json/json/20250517/*/json-20250517.jar)
    json=${candidates[0]}
  fi
  [[ -f $json ]] || { echo 'Set FIXTURE_JSON_JAR to an existing org.json JAR (no downloads)' >&2; exit 1; }
  "${javac[@]}" -cp "$json" -d "$run/classes" "$src/GrantLedger.java" "$src/CallerPolicy.java" \
    "$src/FixtureProtocol.java" "$here"/tests/*.java
  for test in GrantLedgerTest CallerPolicyTest FixtureProtocolTest; do
    "${java[@]}" -cp "$run/classes:$json" "app.smallthingz.control.qa.mcpprovider.$test"
  done
  "${java[@]}" -cp "$run/classes" CheckFixture "$here" "$repo"
  node --test "$here/tests/build-support.test.mjs"
  echo "Host test artifacts: $run"
  exit 0
fi
[[ -f $android && -x $bt/aidl && -x $bt/aapt2 ]] || { echo 'Installed SDK 37/build-tools 37.0.0 required' >&2; exit 1; }
# Verify the fixture preserves the actual production transport, not a protocol facsimile.
for name in IAndroidMcpProvider IAndroidMcpCallback; do
  relative="app/smallthingz/mcp/android/v1/$name.aidl"
  cmp "$here/aidl/$relative" "$repo/app/src/main/aidl/$relative"
  "$bt/aidl" "-p$sdk/platforms/android-37/framework.aidl" "-I$here/aidl" \
    "-o$run/generated" "$here/aidl/$relative"
done
printf -v pin '%064d' 0
if [[ $mode == build ]]; then
  "${java[@]}" -jar "$bt/lib/apksigner.jar" verify --verbose --print-certs "$qa_apk" > "$run/qa-signature.txt"
  "$bt/aapt2" dump badging "$qa_apk" > "$run/qa-badging.txt"
  pin=$(node "$here/build-support.mjs" pin "$run")
fi
mkdir -p "$run/generated/app/smallthingz/control/qa/mcpprovider"
cat > "$run/generated/app/smallthingz/control/qa/mcpprovider/TrustedCaller.java" <<JAVA
package app.smallthingz.control.qa.mcpprovider;
final class TrustedCaller { static final String SHA256 = "$pin"; }
JAVA
# A check-only all-zero pin fails closed in CallerPolicy and never produces an installable APK.
mapfile -t sources < <(rg --files "$here/src" "$run/generated" -g '*.java' | LC_ALL=C sort)
"${javac[@]}" -cp "$android" -d "$run/classes" "${sources[@]}" "$here/FixtureFloatingLaunch.java"
"$bt/aapt2" compile --dir "$here/res" -o "$run/resources.zip"
"${java[@]}" --source 17 "$here/tests/CheckFixture.java" "$here" "$repo"
if [[ $mode == check ]]; then
  echo "AIDL, Java, helper and resource compilation passed: $run (no APK, all-zero rejecting pin)"
  exit 0
fi
"$bt/aapt2" link -o "$run/resources.apk" --manifest "$here/AndroidManifest.xml" -I "$android" "$run/resources.zip"
# Keep the operator's root-only launcher out of the APK.
"${jar[@]}" --create --file "$run/provider-classes.jar" -C "$run/classes" app
"${java[@]}" -cp "$bt/lib/d8.jar" com.android.tools.r8.D8 --min-api 31 --lib "$android" \
  --output "$run/dex" "$run/provider-classes.jar"
cp "$run/resources.apk" "$run/unsigned.apk"
"${jar[@]}" --update --file "$run/unsigned.apk" -C "$run/dex" classes.dex
"$bt/zipalign" -f 4 "$run/unsigned.apk" "$run/aligned.apk"
key="$here/build/fixture-test-signing.jks"
if [[ ! -f $key ]]; then
  "$JAVA_HOME/bin/keytool" "-J-Djava.io.tmpdir=$TMPDIR" -genkeypair -keystore "$key" -storetype JKS \
    -alias fixture -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 3650 \
    -dname 'CN=Control MCP QA Test Fixture' > "$run/key-generation.txt" 2>&1
fi
"${java[@]}" -jar "$bt/lib/apksigner.jar" sign --ks "$key" --ks-key-alias fixture \
  --ks-pass pass:android --key-pass pass:android --out "$run/control-mcp-provider-fixture.apk" "$run/aligned.apk"
"${java[@]}" -jar "$bt/lib/apksigner.jar" verify --verbose --print-certs \
  "$run/control-mcp-provider-fixture.apk" > "$run/fixture-signature.txt"
"$bt/zipalign" -c 4 "$run/control-mcp-provider-fixture.apk"
"$bt/aapt2" dump xmltree "$run/control-mcp-provider-fixture.apk" --file AndroidManifest.xml > "$run/manifest-tree.txt"
"$bt/aapt2" dump resources "$run/control-mcp-provider-fixture.apk" > "$run/resource-table.txt"
mkdir "$run/helper-dex"
"${java[@]}" -cp "$bt/lib/d8.jar" com.android.tools.r8.D8 --min-api 36 --lib "$android" \
  --output "$run/helper-dex" "$run/classes/FixtureFloatingLaunch.class"
"${jar[@]}" --create --file "$run/fixture-floating-launch.jar" -C "$run/helper-dex" classes.dex
node "$here/build-support.mjs" receipt "$run" "$qa_apk" "$pin" "$here" "$JAVA_HOME" "$sdk"
