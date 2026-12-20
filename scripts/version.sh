#!/bin/sh
# The one place Cobalt's version is worked out, the same scheme as SAND
# Harbor's apps (scripts/version.mjs there):
#
#   vYEAR.MONTH.PATCH   e.g. v2026.12.17
#
#   YEAR.MONTH  the month of the commit being built, by its committer date in
#               the committer's own timezone. Nobody bumps it: the line moves
#               when a commit lands in a new month, and a rebuild of an old
#               commit still calls itself what it shipped as. The month is not
#               zero-padded, which keeps the string valid semver.
#   PATCH       the repository's commit count, which only ever grows: it is
#               also the APK's versionCode, so each build installs over the
#               last. A shallow clone has no real count, so it answers 0 — the
#               "unstamped build" mark, never a release — rather than a
#               plausible lie.
#
# Usage:
#   scripts/version.sh           v2026.12.17
#   scripts/version.sh --patch   17
#   scripts/version.sh --date    2026-12
#   scripts/version.sh --all     all three, one per line
#
# The app's Gradle build and the release workflow both ask this script, so an
# APK and the release it is attached to always agree.
set -u

cd "$(dirname "$0")/.." || exit 1

commit_month() {
    month=$(git log -1 --format=%cI 2>/dev/null | cut -c1-7)
    case "$month" in
        [0-9][0-9][0-9][0-9]-[0-9][0-9]) echo "$month" ;;
        # No commit to ask (a tarball, no git): the build clock's month.
        *) date -u +%Y-%m ;;
    esac
}

commit_count() {
    if [ "$(git rev-parse --is-shallow-repository 2>/dev/null)" = "true" ]; then
        echo "version.sh: shallow clone, the commit count is not the real one; reporting patch 0" >&2
        echo 0
        return
    fi
    git rev-list --count HEAD 2>/dev/null || echo 0
}

render() { # month patch
    year=${1%-*}
    month=$(expr "${1#*-}" + 0)
    echo "v$year.$month.$2"
}

case "${1:-}" in
    --patch) commit_count ;;
    --date) commit_month ;;
    --all)
        m=$(commit_month)
        p=$(commit_count)
        render "$m" "$p"
        echo "$p"
        echo "$m"
        ;;
    "") render "$(commit_month)" "$(commit_count)" ;;
    *) echo "usage: $0 [--patch|--date|--all]" >&2; exit 2 ;;
esac
