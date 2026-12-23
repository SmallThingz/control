#!/usr/bin/env bash
# Check tracked and proposed source files, not generated distribution/cache files.
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
failed=0
while IFS= read -r -d '' file; do
    [[ -e "$file" || -L "$file" ]] || continue
    case "${file,,}" in
        *.json|*.jsonl|*.py|*.pyw|*.pyc|*.pyo|*.py.gz|.tmp/*|.worktree/*)
            printf 'Generated, historical, or prohibited source file: %s\n' "$file" >&2
            failed=1
            ;;
    esac
done < <(git ls-files --cached --others --exclude-standard -z)
if (( failed )); then
    exit 1
fi
printf '%s\n' 'Source tree contains no JSON/Python files or tracked agent work directories.'
