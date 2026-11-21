#!/usr/bin/env bash
set -euo pipefail

if [[ $(uname -m) != aarch64 || $(uname -o) != Android ]]; then
    echo 'Run this build on an ARM64 Android device in Termux.' >&2
    exit 1
fi

for tool in aapt2 aidl bash cargo clang curl git java ld.lld llvm-ar llvm-strip python3 rustc sha256sum unzip; do
    if ! command -v "$tool" >/dev/null; then
        printf 'Missing Termux build tool: %s\n' "$tool" >&2
        exit 1
    fi
done

repo_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
cd -- "$repo_dir"
work_dir=${CONTROL_TERMUX_BUILD_DIR:-"$repo_dir/.tmp/phone-build"}
mkdir -p -- "$work_dir"
work_dir=$(cd -- "$work_dir" && pwd -P)
sdk="$work_dir/sdk"
downloads="$work_dir/downloads"
export JAVA_HOME=${JAVA_HOME:-"$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")"}
export ANDROID_HOME="$sdk"
export ANDROID_SDK_ROOT="$sdk"
export ANDROID_USER_HOME="$work_dir/android-home"
export GRADLE_USER_HOME="$work_dir/gradle-home"
export CARGO_TARGET_DIR="$work_dir/cargo-target"
export CARGO_BUILD_JOBS=${CARGO_BUILD_JOBS:-2}

mkdir -p -- "$downloads" "$sdk/platforms" "$sdk/build-tools" "$sdk/ndk" \
    "$ANDROID_USER_HOME" "$GRADLE_USER_HOME" "$work_dir/tmp"
stage=$(mktemp -d "$work_dir/staging.XXXXXX")
trap 'rm -rf -- "$stage"' EXIT
google_sdk=https://dl.google.com/android/repository

install_archive() {
    local archive=$1
    local sha256=$2
    local destination=$3
    shift 3
    if [[ -f "$destination/source.properties" ]]; then
        return
    fi

    if ! printf '%s  %s\n' "$sha256" "$downloads/$archive" | sha256sum --check --status; then
        curl --fail --silent --show-error --location --retry 2 \
            --output "$stage/$archive" "$google_sdk/$archive"
        printf '%s  %s\n' "$sha256" "$stage/$archive" | sha256sum --check
        mv -f -- "$stage/$archive" "$downloads/$archive"
    fi

    local extraction="$stage/extract-$archive"
    mkdir -- "$extraction"
    unzip -q "$downloads/$archive" "$@" -d "$extraction"
    local roots=("$extraction"/*)
    if [[ ${#roots[@]} != 1 || ! -f "${roots[0]}/source.properties" ]]; then
        printf 'Unexpected Android package layout in %s.\n' "$archive" >&2
        return 1
    fi
    mv -T -- "${roots[0]}" "$destination"
}

install_archive platform-37.0_r02.zip 840b23e827f96e64aea4c89a1194aac3dc5f6bad37edb231c5c795d890330e8d \
    "$sdk/platforms/android-37.0"
install_archive build-tools_r36_linux.zip 5d9ac77fb6ff43d9da518a337b4fcf8f9097113df531d99ccefe80ef7ce8250b \
    "$sdk/build-tools/36.0.0"
install_archive build-tools_r37_linux.zip 01af179347cbcd9c208b7f8171f7b21f6dd1d2f85bcd15e88caa51d5d7b86060 \
    "$sdk/build-tools/37.0.0"
ndk="$sdk/ndk/29.0.14206865"
install_archive android-ndk-r29-linux.zip 4abbbcdc842f3d4879206e9695d52709603e52dd68d3c1fff04b3b5e7a308ecf \
    "$ndk" 'android-ndk-r29/source.properties' \
    'android-ndk-r29/toolchains/llvm/prebuilt/linux-x86_64/sysroot/*' \
    'android-ndk-r29/toolchains/llvm/prebuilt/linux-x86_64/lib/clang/21/*'

if [[ ! -f "$work_dir/repository2-3.xml" ]]; then
    curl --fail --silent --show-error --location --retry 2 \
        --output "$stage/repository2-3.xml" "$google_sdk/repository2-3.xml"
    mv -- "$stage/repository2-3.xml" "$work_dir/repository2-3.xml"
fi

# Android SDK tooling uses package.xml to discover installed minor API versions.
python3 - "$work_dir" "$stage" <<'PYTHON'
import pathlib
import sys
from xml.dom import minidom

work = pathlib.Path(sys.argv[1])
staging = pathlib.Path(sys.argv[2])
sdk = work / "sdk"
packages = {
    "platforms;android-37.0": sdk / "platforms/android-37.0",
    "build-tools;36.0.0": sdk / "build-tools/36.0.0",
    "build-tools;37.0.0": sdk / "build-tools/37.0.0",
    "ndk;29.0.14206865": sdk / "ndk/29.0.14206865",
}
catalog = minidom.parse(str(work / "repository2-3.xml"))
remote = {node.getAttribute("path"): node for node in catalog.getElementsByTagName("remotePackage")}
licenses = {node.getAttribute("id"): node for node in catalog.getElementsByTagName("license")}
common = "http://schemas.android.com/repository/android/common/02"
for package, destination in packages.items():
    metadata = destination / "package.xml"
    if metadata.is_file():
        continue
    official = remote[package]
    local = minidom.Document()
    root = local.createElementNS(common, "common:repository")
    root.setAttribute("xmlns:common", common)
    attributes = catalog.documentElement.attributes
    for index in range(attributes.length):
        attribute = attributes.item(index)
        if attribute.name.startswith("xmlns:"):
            root.setAttribute(attribute.name, attribute.value)
    local.appendChild(root)

    license_refs = official.getElementsByTagName("uses-license")
    if license_refs:
        license_id = license_refs[0].getAttribute("ref")
        root.appendChild(local.importNode(licenses[license_id], deep=True))

    installed = local.createElement("localPackage")
    installed.setAttribute("path", package)
    installed.setAttribute("obsolete", official.getAttribute("obsolete") or "false")
    for child in official.childNodes:
        if child.nodeType == child.ELEMENT_NODE and child.tagName not in ("archives", "channelRef"):
            installed.appendChild(local.importNode(child, deep=True))
    root.appendChild(installed)
    staged = staging / (package.replace(";", "-") + ".xml")
    staged.write_bytes(local.toxml(encoding="UTF-8"))
    staged.replace(metadata)
PYTHON

# AGP may use the major-only hash when compileSdk is written as an integer.
ln -sfnT android-37.0 "$sdk/platforms/android-37"
aapt2_path=$(command -v aapt2)
aidl_path=$(command -v aidl)
for version in 36.0.0 37.0.0; do
    ln -sfnT "$aapt2_path" "$sdk/build-tools/$version/aapt2"
    ln -sfnT "$aidl_path" "$sdk/build-tools/$version/aidl"
done

# The app's bridge script looks in this NDK directory. The sysroot is Google's
# API-28 target data, while the host compiler and tools come from Termux.
toolchain="$ndk/toolchains/llvm/prebuilt/linux-x86_64"
mkdir -p -- "$toolchain/bin"
bash_path=$(command -v bash)
{
    printf '#!%s\n' "$bash_path"
    printf 'clang_path=%q\n' "$(command -v clang)"
    cat <<'WRAPPER'
set -euo pipefail
toolchain=$(cd -- "$(dirname -- "$0")/.." && pwd -P)
exec "$clang_path" --target=aarch64-linux-android28 \
    --sysroot="$toolchain/sysroot" -resource-dir "$toolchain/lib/clang/21" \
    --ld-path="$toolchain/bin/ndk-lld" "$@"
WRAPPER
} > "$stage/aarch64-linux-android28-clang"

{
    printf '#!%s\n' "$bash_path"
    printf 'lld_path=%q\n' "$(command -v ld.lld)"
    cat <<'WRAPPER'
set -euo pipefail
toolchain=$(cd -- "$(dirname -- "$0")/.." && pwd -P)
linker_arguments=()
for argument in "$@"; do
    # Keep Termux host library searches out of the Android app's ELF files.
    case "$argument" in
        "-rpath=$toolchain/sysroot/usr/lib"|"-L/system/lib64") continue ;;
    esac
    linker_arguments+=("$argument")
done
exec "$lld_path" "${linker_arguments[@]}"
WRAPPER
} > "$stage/ndk-lld"

chmod 755 "$stage/aarch64-linux-android28-clang" "$stage/ndk-lld"
mv -f -- "$stage/aarch64-linux-android28-clang" "$stage/ndk-lld" "$toolchain/bin/"
ln -sfnT "$(command -v llvm-ar)" "$toolchain/bin/llvm-ar"
ln -sfnT "$(command -v llvm-strip)" "$toolchain/bin/llvm-strip"

rm -rf -- "$stage"
trap - EXIT

if [[ $# == 0 ]]; then
    set -- :app:testDebugUnitTest :app:assembleDebug
fi
exec sh ./gradlew --no-daemon --no-watch-fs --no-parallel --max-workers=2 --console=plain \
    --no-build-cache --no-configuration-cache \
    "-Dorg.gradle.jvmargs=-Xmx1740m -XX:MaxMetaspaceSize=512m -Dfile.encoding=UTF-8 -Djava.io.tmpdir=$work_dir/tmp" \
    -Dorg.gradle.native=false -Pandroid.builder.sdkDownload=false \
    -Pkotlin.compiler.execution.strategy=in-process "-Pandroid.aapt2FromMavenOverride=$aapt2_path" "$@"
