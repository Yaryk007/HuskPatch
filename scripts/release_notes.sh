#!/bin/bash
# release_notes.sh <channel> <base-ref or ""> <repo> <tag> [notes-file]
# Writes a release body in Markdown to stdout: your own notes (if any), then every change since <base-ref> in detail
# (each commit on this branch, its summary split into points, its message body under it), then the build's details.
# channel: stable | beta | dev. With no base ref, the last 40 commits are listed.
set -euo pipefail
CHANNEL="$1"; BASE="${2:-}"; REPO="$3"; TAG="$4"; NOTES="${5:-}"
PLIST=src/app/Husk/Info.plist
plist() { /usr/bin/awk -v k="$1" '$0 ~ "<key>"k"</key>" { getline; gsub(/.*<string>|<\/string>.*/, ""); print; exit }' "$PLIST"; }
VERSION="$(plist CFBundleShortVersionString)"; BUILD="$(plist CFBundleVersion)"

case "$CHANNEL" in
  dev)  echo "> [!WARNING]"; echo "> **Developer build.** Made from work in progress to test new things. Expect bugs, and keep the last stable release if you rely on HuskPatch."; echo ;;
  beta) echo "> [!NOTE]"; echo "> **Beta build.** Ready for testing before the next stable release. Some things may still change."; echo ;;
esac

if [ -n "$NOTES" ] && grep -q "[^[:space:]]" "$NOTES" 2>/dev/null; then cat "$NOTES"; echo; echo; fi

if [ -n "$BASE" ]; then RANGE="$BASE..HEAD"; SINCE="since $BASE"; else RANGE="-40 HEAD"; SINCE="(the last 40 changes)"; fi
# shellcheck disable=SC2086
COMMITS=$(git log --first-parent --format=%H $RANGE)
COUNT=$(printf '%s\n' "$COMMITS" | grep -c . || true)

echo "## What's changed $SINCE"
echo
if [ "$COUNT" -eq 0 ]; then echo "No code changes since the last release."; echo; fi
for c in $COMMITS; do
  subj=$(git log -1 --format=%s "$c")
  short=$(git log -1 --format=%h "$c")
  date=$(git log -1 --format=%cs "$c")
  # the summary's own points ("a; b; c") become sub-points under its first one
  first="${subj%%; *}"
  echo "### $first"
  echo "<sub>[\`$short\`](https://github.com/$REPO/commit/$c) · $date</sub>"
  echo
  if [ "$first" != "$subj" ]; then
    rest="${subj#*; }"
    printf '%s\n' "$rest" | perl -ne 'chomp; for (split /; /) { next unless /\S/; print "- \u$_\n" }'
  fi
  # the message body, without trailers (Co-Authored-By, Signed-off-by)
  body=$(git log -1 --format=%b "$c" | grep -viE '^(co-authored-by|signed-off-by):' | sed -e :a -e '/^\n*$/{$d;N;ba' -e '}' || true)
  if [ -n "$body" ]; then
    printf '%s\n' "$body" | sed -E 's/^[*] /- /'
  fi
  files=$(git show --format= --shortstat "$c" | sed 's/^ *//')
  [ -n "$files" ] && echo && echo "<sub>$files</sub>"
  echo
done

echo "## Build"
echo
echo "| | |"
echo "|---|---|"
echo "| Version | $VERSION (build $BUILD) |"
case "$CHANNEL" in dev) ch="Developer build";; beta) ch="Beta build";; *) ch="Stable";; esac
echo "| Channel | $ch |"
echo "| Branch | \`$(git rev-parse --abbrev-ref HEAD 2>/dev/null || echo detached)\` |"
echo "| Commit | [\`$(git rev-parse --short HEAD)\`](https://github.com/$REPO/commit/$(git rev-parse HEAD)) |"
echo "| Changes | $COUNT |"
[ -n "$BASE" ] && echo "| Full diff | [$BASE...$TAG](https://github.com/$REPO/compare/$BASE...$TAG) |"
echo
echo "**Install:** download \`HuskPatch-$TAG.ipa\` below and sideload it (or the \`.tipa\` with TrollStore)."
