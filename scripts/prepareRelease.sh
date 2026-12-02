#!/bin/bash
# Creates the GitHub release for the current Minecraft version: generates the
# release notes (commits + checksums) and replaces the moving "ver-<mcVersion>" release.
#
# Environment:
#   GITHUB_REPO   (required) owner/repo
#   BUILD_NUMBER  (required)
#   GITHUB_SHA    (optional) commit to release, defaults to HEAD
#   MC_VERSION    (optional) defaults to mcVersion from gradle.properties
#   GH_TOKEN / GITHUB_TOKEN  used by gh
#   RELEASE_NOTES (optional) notes file, defaults to RELEASE.md
#   ARTIFACTS_ROOT (optional) directory containing pufferfish-server/ and pufferfish-api/, defaults to .
#
# Usage: scripts/prepareRelease.sh [--dry-run]   (or DRY_RUN=1)
set -euo pipefail

DRY_RUN="${DRY_RUN:-0}"
for arg in "$@"; do
  case "$arg" in
    --dry-run) DRY_RUN=1 ;;
    *) echo "❌Unknown argument: $arg" >&2; exit 2 ;;
  esac
done

cd "$(dirname "${BASH_SOURCE[0]}")/.."

: "${GITHUB_REPO:?❌GITHUB_REPO is required (owner/repo)}"
: "${BUILD_NUMBER:?❌BUILD_NUMBER is required}"
GITHUB_SHA="${GITHUB_SHA:-$(git rev-parse HEAD)}"
if [ -z "${MC_VERSION:-}" ]; then
  MC_VERSION=$(sed -n 's/^mcVersion[[:space:]]*=[[:space:]]*//p' gradle.properties | head -n1 | tr -d '[:space:]')
  [ -n "$MC_VERSION" ] || { echo "❌MC_VERSION is not set and mcVersion was not found in gradle.properties" >&2; exit 1; }
fi

RELEASE_TAG="ver-${MC_VERSION}"
RELEASE_NAME="🐡 Pufferfish ${MC_VERSION} (Build ${BUILD_NUMBER})"
RELEASE_NOTES="${RELEASE_NOTES:-RELEASE.md}"
ARTIFACTS_ROOT="${ARTIFACTS_ROOT:-.}"

# Runs a command, or only prints it in dry-run mode
run() {
  if [ "$DRY_RUN" = "1" ]; then
    echo "🧪[dry-run] $*"
  else
    "$@"
  fi
}

echo "✨Release: $RELEASE_NAME (tag $RELEASE_TAG, commit $GITHUB_SHA)"

# Branch name
CURRENT_BRANCH=$(git rev-parse --abbrev-ref HEAD)
echo "✨Current branch: $CURRENT_BRANCH"

# Latest tag name (git describe fails when there are no tags, which must not abort the script)
LATEST_TAG=$(git describe --tags --abbrev=0 2>/dev/null || true)
if [ -z "$LATEST_TAG" ]; then
  LATEST_TAG=$(git rev-list --max-parents=0 HEAD | tail -n1)
  echo "⚠️No previous release found. Using initial commit."
else
  echo "✨Latest tag: $LATEST_TAG"
fi

# Commit of the latest tag
LAST_RELEASE_COMMIT=$(git rev-list -n 1 "$LATEST_TAG")
echo "✨Last release commit: $LAST_RELEASE_COMMIT"

# Commits log
COMMIT_LOG=$(git log "$LAST_RELEASE_COMMIT"..HEAD --pretty=format:"- [\`%h\`](https://github.com/${GITHUB_REPO}/commit/%H) %s (%an)")
if [ -z "$COMMIT_LOG" ]; then
  COMMIT_LOG="⚠️No new commits since $LATEST_TAG."
else
  echo "✅Commits log generated"
fi

# Jars
shopt -s nullglob
SERVER_JARS=("$ARTIFACTS_ROOT"/pufferfish-server/build/libs/pufferfish-paperclip-*.jar)
API_JARS=("$ARTIFACTS_ROOT"/pufferfish-api/build/libs/pufferfish-api-*.jar)
if [ ${#SERVER_JARS[@]} -eq 0 ]; then
  echo "❌No paperclip jar found at $ARTIFACTS_ROOT/pufferfish-server/build/libs/pufferfish-paperclip-*.jar; refusing to release without the server jar" >&2
  exit 1
fi

# Release notes (start from an empty file)
{
  echo "### 📜 Commits:"
  echo ""
  echo "$COMMIT_LOG"
  echo ""
  echo "### 🔒 Checksums"
} > "$RELEASE_NOTES"

for file in "${SERVER_JARS[@]}"; do
  SHA256=$(sha256sum "$file" | awk '{ print $1 }')
  SHA512=$(sha512sum "$file" | awk '{ print $1 }')
  FILENAME=$(basename "$file")

  {
    echo "|           | $FILENAME |"
    echo "| --------- | --------- |"
    echo "| SHA256    | $SHA256   |"
    echo "| SHA512    | $SHA512   |"
  } >> "$RELEASE_NOTES"

  echo "🔒Checksums calculated for $file:"
  echo "   SHA256: $SHA256"
  echo "   SHA512: $SHA512"
done

if [ "$DRY_RUN" = "1" ]; then
  echo "🧪[dry-run] Release notes ($RELEASE_NOTES):"
  sed 's/^/    /' "$RELEASE_NOTES"
fi

# Replace the existing release (one moving release/tag per Minecraft version)
if [ "$DRY_RUN" = "1" ]; then
  echo "🧪[dry-run] would check for an existing release/tag $RELEASE_TAG with gh"
  run gh release delete "$RELEASE_TAG" --cleanup-tag -y --repo "$GITHUB_REPO"
else
  VIEW_ERR=$(gh release view "$RELEASE_TAG" --repo "$GITHUB_REPO" 2>&1 >/dev/null) && RELEASE_EXISTS=1 || RELEASE_EXISTS=0
  if [ "$RELEASE_EXISTS" = "0" ] && ! grep -qi "not found" <<<"$VIEW_ERR"; then
    echo "❌Could not check for an existing release: $VIEW_ERR" >&2
    exit 1
  fi
  if [ "$RELEASE_EXISTS" = "1" ]; then
    echo "🗑️Deleting existing release $RELEASE_TAG"
    gh release delete "$RELEASE_TAG" --cleanup-tag -y --repo "$GITHUB_REPO"
  fi
  # The release may be gone while the tag remains
  if gh api "repos/$GITHUB_REPO/git/ref/tags/$RELEASE_TAG" >/dev/null 2>&1; then
    echo "🗑️Deleting leftover tag $RELEASE_TAG"
    gh api -X DELETE "repos/$GITHUB_REPO/git/refs/tags/$RELEASE_TAG" >/dev/null 2>&1 || echo "⚠️Could not delete tag $RELEASE_TAG (already gone?)"
  fi
fi

echo "🚀Creating release"
run gh release create "$RELEASE_TAG" --repo "$GITHUB_REPO" --target "$GITHUB_SHA" \
  --title "$RELEASE_NAME" --notes-file "$RELEASE_NOTES" \
  "${SERVER_JARS[@]}" "${API_JARS[@]}"
echo "✅Release $RELEASE_TAG done"
