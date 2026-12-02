#!/bin/bash
# Generates a comma-separated list of modules to skip during publishing.
#
# Usage:
#   generate-modules-to-skip.sh --release   Modules to skip for Maven Central release publishing.
#                                            Skips all test/ modules except those in test-modules-publish-allowlist.txt,
#                                            plus the modules in INTERNAL_ONLY_MODULES.
#   generate-modules-to-skip.sh --docs       Modules to skip for javadoc generation.
#                                            Skips all test/ modules + v2-migration + INTERNAL_ONLY_MODULES.
set -euo pipefail
SCRIPT_DIR=$(cd "$(dirname "$0")" && pwd)
REPO_ROOT=$(cd "$SCRIPT_DIR/../.." && pwd)
ALLOWLIST="$SCRIPT_DIR/test-modules-publish-allowlist.txt"
# Non-test modules that are vended internally only and never published to Maven Central.
INTERNAL_ONLY_MODULES="dynamodb-mapper"

if [[ "$1" == "--docs" ]]; then
  echo "$(ls "$REPO_ROOT/test/" | tr '\n' ',' | sed 's/,$//'),v2-migration,$INTERNAL_ONLY_MODULES"
elif [[ "$1" == "--release" ]]; then
  echo "$(ls "$REPO_ROOT/test/" | grep -vxFf "$ALLOWLIST" | tr '\n' ',' | sed 's/,$//'),$INTERNAL_ONLY_MODULES"
else
  echo "Usage: $0 --release | --docs" >&2
  exit 1
fi
