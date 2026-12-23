#!/usr/bin/env bash
set -euo pipefail
script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
source_file=scripts/LocaleValidator.groovy
if [[ ${1:-} == --test ]]; then
    shift
    if [[ $# -ne 0 ]]; then
        printf '%s\n' '--test does not accept additional arguments' >&2
        exit 2
    fi
    source_file=scripts/test_validate_locales.groovy
fi
exec bash "$script_dir/run-jvm-check.sh" "$source_file" "$@"
