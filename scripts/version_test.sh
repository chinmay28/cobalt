#!/bin/sh
# Tests for scripts/version.sh, each in a throwaway repository.
# Run: scripts/version_test.sh
set -u
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failures=0

check() { # name want got
    if [ "$2" = "$3" ]; then
        echo "ok   $1"
    else
        echo "FAIL $1: want '$2', got '$3'"
        failures=$((failures + 1))
    fi
}

repo() { # dir: a repository with version.sh in it and no commits
    mkdir -p "$1/scripts"
    cp "$here/version.sh" "$1/scripts/"
    git -C "$1" init -q
    git -C "$1" config user.email t@example.invalid
    git -C "$1" config user.name t
}

commit() { # dir committer-date
    GIT_COMMITTER_DATE="$2" GIT_AUTHOR_DATE="$2" git -C "$1" commit -q --allow-empty -m c
}

r="$work/plain"
repo "$r"
commit "$r" "2026-03-30T10:00:00+00:00"
commit "$r" "2026-12-01T09:00:00+00:00"
commit "$r" "2026-12-05T09:00:00+00:00"
check "version is the commit's month and the count" "v2026.12.3" "$("$r/scripts/version.sh")"
check "patch is the commit count" "3" "$("$r/scripts/version.sh" --patch)"
check "date is the commit's month" "2026-12" "$("$r/scripts/version.sh" --date)"
check "all three, one per line" "v2026.12.3 3 2026-12" "$("$r/scripts/version.sh" --all | tr '\n' ' ' | sed 's/ $//')"

r="$work/padded"
repo "$r"
commit "$r" "2027-01-15T12:00:00+00:00"
check "month is not zero-padded" "v2027.1.1" "$("$r/scripts/version.sh")"

r="$work/zone"
repo "$r"
# 23:30 on 31 March in UTC-5 is April in UTC; the committer's own month wins.
commit "$r" "2026-03-31T23:30:00-05:00"
check "month is in the committer's timezone" "v2026.3.1" "$("$r/scripts/version.sh")"

r="$work/deep"
repo "$r"
commit "$r" "2026-12-01T09:00:00+00:00"
commit "$r" "2026-12-02T09:00:00+00:00"
git clone -q --depth 1 "file://$r" "$work/shallow"
mkdir -p "$work/shallow/scripts" && cp "$here/version.sh" "$work/shallow/scripts/"
check "a shallow clone is patch 0" "0" "$("$work/shallow/scripts/version.sh" --patch 2>/dev/null)"
check "a shallow clone says why" "1" "$("$work/shallow/scripts/version.sh" --patch 2>&1 >/dev/null | grep -c "shallow clone, ")"

mkdir -p "$work/nogit/scripts"
cp "$here/version.sh" "$work/nogit/scripts/"
check "no git is the build clock's month, patch 0" "$(date -u +v%Y).$(expr "$(date -u +%m)" + 0).0" \
    "$(GIT_CEILING_DIRECTORIES="$work" "$work/nogit/scripts/version.sh")"

"$here/version.sh" --bogus >/dev/null 2>&1
check "an unknown flag is a usage error" "2" "$?"

[ "$failures" -eq 0 ] || { echo "$failures failed"; exit 1; }
