#!/usr/bin/env bash
# Run source checks with Gradle's existing Groovy runtime, without Gradle.
set -euo pipefail
script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
repo_dir=$(cd -- "$script_dir/.." && pwd)
if [[ $# -eq 0 ]]; then
    printf '%s\n' 'Usage: bash scripts/run-jvm-check.sh scripts/check.groovy [arguments ...]' >&2
    exit 2
fi
source_file=$1
shift
if [[ $source_file != /* ]]; then source_file="$repo_dir/$source_file"; fi
if [[ $source_file != *.groovy || ! -f $source_file ]]; then
    printf '%s\n' 'Expected an existing Groovy source check.' >&2
    exit 2
fi
java_command=java
if [[ -n ${JAVA_HOME:-} ]]; then java_command="$JAVA_HOME/bin/java"; fi

# An installed Gradle or the repository's already-cached wrapper distribution
# supplies Groovy. Never download a runtime or configure/build the Android app.
groovy_jars=()
if [[ -n ${GRADLE_HOME:-} ]]; then
    for jar in "$GRADLE_HOME"/lib/groovy-[0-9]*.jar; do
        [[ ! -f $jar ]] || groovy_jars+=("$jar")
    done
else
    distribution=$(sed -n 's/^distributionUrl=.*\/\(gradle-[^/]*\)\.zip\r\{0,1\}$/\1/p' "$repo_dir/gradle/wrapper/gradle-wrapper.properties")
    if [[ -z $distribution || $distribution == */* ]]; then
        printf '%s\n' 'Cannot identify the Gradle wrapper distribution; set GRADLE_HOME.' >&2
        exit 2
    fi
    for jar in "${GRADLE_USER_HOME:-$HOME/.gradle}/wrapper/dists/$distribution"/*/gradle-*/lib/groovy-[0-9]*.jar; do
        [[ ! -f $jar ]] || groovy_jars+=("$jar")
    done
fi
if [[ ${#groovy_jars[@]} -eq 0 ]]; then
    printf '%s\n' 'Groovy runtime unavailable. Set GRADLE_HOME to an installed Gradle, or GRADLE_USER_HOME to the existing wrapper cache.' >&2
    exit 2
fi

exec "$java_command" "-Dcontrol.locales.repo=$repo_dir" -cp "${groovy_jars[0]}:$script_dir" \
    groovy.ui.GroovyMain "$source_file" "$@"
