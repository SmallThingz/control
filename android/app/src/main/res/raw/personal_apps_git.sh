set -euo pipefail
exec 2>/dev/null
operation=$1
remote=$2
account=$3
authentication=$4
checkout=$5
port=$6
proof=$7
acknowledgement=$8
previous_checkout=$9
exec 3<>/dev/tcp/127.0.0.1/"$port"
printf '%s\n' "$proof" >&3
IFS= read -r -t 5 reply <&3
[[ "$reply" == "$acknowledgement" ]] || exit 1
finished=false
stage=
cleanup() {
    if [[ -n "$stage" ]]; then rm -rf -- "$stage"; fi
    if [[ "$finished" == false ]]; then printf 'ERROR\ngit_failed\n' >&3 || true; fi
}
trap cleanup EXIT
fail() { printf 'ERROR\n%s\n' "$1" >&3; finished=true; exit 1; }
command -v git >/dev/null || fail missing_git
command -v flock >/dev/null || fail missing_git
export GIT_TERMINAL_PROMPT=0
export GIT_LFS_SKIP_SMUDGE=1
if [[ "$operation" == sync ]]; then
    export GH_PROMPT_DISABLED=1 GIT_ASKPASS=false SSH_ASKPASS_REQUIRE=never
    export GIT_SSH_COMMAND='ssh -o BatchMode=yes -o StrictHostKeyChecking=yes'
fi
# Git uses the user's selected credential helper or SSH setup. No credentials are persisted here.
git_options=(-c core.hooksPath=/dev/null -c protocol.file.allow=never -c protocol.ext.allow=never)
if [[ "$authentication" == github-cli && "$operation" != preview ]]; then
    command -v gh >/dev/null || fail github_login
    [[ "$(gh api user --jq .login)" == "$account" ]] || fail github_login
    git_options+=(-c credential.helper= -c 'credential.helper=!gh auth git-credential')
fi
git_command() { git "${git_options[@]}" "$@"; }
base=${checkout%/checkouts/*}
[[ ! -L "${base%/apps-repository}" && ! -L "$base" && ! -L "$base/checkouts" ]] || fail invalid_checkout
mkdir -p -- "$base/checkouts"
exec 4>"$base/operation.lock"
flock -n 4 || fail busy
# These names are private temporary directories, never published worktrees.
for abandoned in "$base/checkouts/".clone-* "$base/checkouts/".refresh-* "$base/".preview-*; do
    if [[ -d "$abandoned" && ! -L "$abandoned" ]]; then rm -rf -- "$abandoned"; fi
done
if [[ "$operation" == create ]]; then
    [[ "$authentication" == github-cli ]] || fail github_login
    name=${remote#https://github.com/}
    name=${name%.git}
    [[ "$name" == "$account/"* && "$name" != */*/* ]] || fail invalid_remote
    # An already-created repository is reusable after an interrupted initial clone.
    if ! gh repo view "$name" --json name >/dev/null; then
        gh repo create "$name" --private --add-readme >/dev/null || fail create_failed
    fi
fi
if [[ -e "$checkout" || -L "$checkout" ]]; then
    [[ -d "$checkout" && ! -L "$checkout" && -d "$checkout/.git" && ! -L "$checkout/.git" ]] || fail invalid_checkout
    [[ -f "$checkout/.git/control-managed" && ! -L "$checkout/.git/control-managed" &&
        "$(cat "$checkout/.git/control-managed")" == 1 ]] || fail invalid_checkout
    # Compare the selected identity before Git's normal transport/authentication URL rewrites.
    [[ "$(git_command -C "$checkout" config --get remote.origin.url)" == "$remote" ]] || fail wrong_remote
else
    [[ "$operation" != preview ]] || fail missing_checkout
    stage=$(mktemp -d "$base/checkouts/.clone-XXXXXXXX")
    git_command clone --depth=1 --recurse-submodules --shallow-submodules -- "$remote" "$stage" >/dev/null || fail clone_failed
    printf '1\n' >"$stage/.git/control-managed"
    # Empty repositories remain valid authoring worktrees.
    git_command -C "$stage" rev-parse --verify HEAD >/dev/null 2>&1 &&
        git_command -C "$stage" update-ref refs/control/synced HEAD || true
    mv -T -- "$stage" "$checkout"
    stage=
fi
if [[ "$operation" == update || "$operation" == sync ]]; then
    worktree_status=$(git_command -C "$checkout" status --porcelain --untracked-files=all --ignore-submodules=none) || fail invalid_checkout
    [[ -z "$worktree_status" ]] || fail dirty_checkout
    current=$(git_command -C "$checkout" rev-parse --verify HEAD) || current=
    synced=$(git_command -C "$checkout" rev-parse --verify refs/control/synced) || synced=
    # Stage the complete shallow successor. The existing checkout survives every fetch failure.
    stage=$(mktemp -d "$base/checkouts/.refresh-XXXXXXXX")
    git_command clone --depth=1 --recurse-submodules --shallow-submodules -- "$remote" "$stage" >/dev/null || fail clone_failed
    printf '1\n' >"$stage/.git/control-managed"
    remote_head=$(git_command -C "$stage" rev-parse --verify HEAD) || fail empty_checkout
    [[ -z "$current" || "$current" == "$synced" || "$current" == "$remote_head" ]] || fail unpublished_commits
    git_command -C "$stage" update-ref refs/control/synced HEAD
    worktree_status=$(git_command -C "$checkout" status --porcelain --untracked-files=all --ignore-submodules=none) || fail invalid_checkout
    [[ -z "$worktree_status" ]] || fail dirty_checkout
    current_after=$(git_command -C "$checkout" rev-parse --verify HEAD) || current_after=
    [[ "$current_after" == "$current" ]] || fail dirty_checkout
    # Retain the old worktree, including ignored files and reflogs. The receiver selects the successor.
    if [[ "$operation" == sync && "$current" == "$remote_head" && "$synced" == "$current" ]]; then
        rm -rf -- "$stage"
    else
        checkout_name=${checkout##*/}
        checkout="$base/checkouts/${checkout_name:0:64}-$(date +%s)-$$"
        mv -T -- "$stage" "$checkout"
    fi
    stage=
fi
printf 'READY\n%s\n' "$checkout" >&3
if [[ "$operation" == preview || "$operation" == sync ]]; then
    cd -- "$checkout"
    # --recurse-submodules enumerates the index in each initialized submodule. New files need git add.
    stage=$(mktemp -d "$base/.preview-XXXXXXXX")
    submodules=$(git_command submodule status --recursive) || fail submodules_unavailable
    [[ "$submodules" != -* && "$submodules" != *$'\n-'* ]] || fail submodules_unavailable
    git_command ls-files --cached --recurse-submodules -z >"$stage/paths" || fail submodules_unavailable
    while IFS= read -r -d '' path; do
        [[ "$path" == */* ]] || continue
        slug=${path%%/*}
        [[ "$slug" =~ ^[a-z0-9]+(-[a-z0-9]+)*$ && ${#slug} -le 64 ]] || continue
        native=false
        if [[ -f "$slug/plugin.json" ]]; then
            [[ ! -e "$slug/index.html" && ! -e "$slug/drawing.ui" ]] || fail native_source_invalid
            native=true
        elif [[ ! -f "$slug/index.html" && ! -f "$slug/drawing.ui" ]]; then continue
        fi
        relative=${path#*/}
        if [[ "$native" == false ]]; then
            case "/$path/" in */.*/*) continue ;; esac
            case "$relative" in
                index.html|drawing.ui|title.txt|start.sh|backend.port|autostart|*.css|*.js|*.mjs|*.json|*.woff|*.woff2|*.png|*.jpg|*.jpeg|*.gif|*.webp|*.svg|*.ico|*.avif) ;;
                *) continue ;;
            esac
        fi
        [[ "$path" != *$'\n'* && "$path" != *$'\r'* ]] || fail invalid_source
        parent=$path
        while [[ "$parent" == */* ]]; do
            [[ ! -L "$parent" ]] || fail invalid_source
            parent=${parent%/*}
        done
        [[ ! -L "$parent" && ! -L "$path" ]] || fail invalid_source
        # A tracked deletion is reflected in the new snapshot.
        [[ -e "$path" ]] || continue
        [[ -f "$path" ]] || fail invalid_source
        stamp=$(stat -c '%i|%s|%y|%z' -- "$path")
        size=$(stat -c %s -- "$path")
        [[ "$size" -le 2097152 ]] || fail source_too_large
        printf 'FILE\n%s\n%s\n' "$path" "$size" >&3
        head -c "$size" -- "$path" >&3
        [[ "$(stat -c '%i|%s|%y|%z' -- "$path")" == "$stamp" ]] || fail source_changed
    done <"$stage/paths"
fi
printf 'DONE\n' >&3
finished=true
IFS= read -r -t 10 reply <&3 || exit 0
[[ "$reply" == COMMITTED ]] || exit 0
for candidate in "$base/checkouts/"*; do
    [[ "$candidate" != "$checkout" && "$candidate" != "$previous_checkout" ]] || continue
    [[ -d "$candidate/.git" && ! -L "$candidate" && ! -L "$candidate/.git" ]] || continue
    [[ -f "$candidate/.git/control-managed" && ! -L "$candidate/.git/control-managed" &&
        "$(cat "$candidate/.git/control-managed")" == 1 ]] || continue
    head=$(git_command -C "$candidate" rev-parse --verify HEAD) || continue
    synced=$(git_command -C "$candidate" rev-parse --verify refs/control/synced) || continue
    [[ "$head" == "$synced" ]] || continue
    references=$(git_command -C "$candidate" for-each-ref --format='%(objectname)' refs/heads refs/tags refs/stash) || continue
    clean_references=true
    while IFS= read -r reference; do
        [[ -z "$reference" || "$reference" == "$head" ]] || clean_references=false
    done <<<"$references"
    [[ "$clean_references" == true ]] || continue
    dirty=$(git_command -C "$candidate" status --porcelain --untracked-files=all --ignored --ignore-submodules=none) || continue
    [[ -z "$dirty" ]] || continue
    # Nested repositories can contain ignored files that the parent's status omits.
    git_command -C "$candidate" submodule foreach --recursive --quiet \
        'dirty=$(git status --porcelain --untracked-files=all --ignored) || exit 1
         test -z "$dirty" || exit 1
         head=$(git rev-parse --verify HEAD) || exit 1
         references=$(git for-each-ref --format="%(objectname)" refs/heads refs/tags refs/stash) || exit 1
         while IFS= read -r reference; do
             test -z "$reference" || test "$reference" = "$head" || exit 1
         done <<EOF
$references
EOF' >/dev/null || continue
    rm -rf -- "$candidate"
done
