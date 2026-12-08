#!/usr/bin/env bash
# Builds dmn-lsp, packages the DMN Decision DSL VS Code extension (.vsix), and installs it.
#
# Usage:
#   ./scripts/install-vscode-plugin.sh
#   ./scripts/install-vscode-plugin.sh --offline --code-cmd cursor
#   ./scripts/install-vscode-plugin.sh --skip-install

set -euo pipefail

SKIP_MAVEN_BUILD=0
OFFLINE=0
SKIP_INSTALL=0
CODE_CMD="code"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --skip-maven-build) SKIP_MAVEN_BUILD=1; shift ;;
    --offline)          OFFLINE=1; shift ;;
    --skip-install)     SKIP_INSTALL=1; shift ;;
    --code-cmd)         CODE_CMD="$2"; shift 2 ;;
    -h|--help)
      sed -n '2,8p' "$0"
      exit 0
      ;;
    *)
      echo "Unknown option: $1" >&2
      exit 2
      ;;
  esac
done

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
LSP_TARGET="$REPO_ROOT/dmn-lsp/target"
EXT_DIR="$REPO_ROOT/editors/vscode"
EXT_SERVER_DIR="$EXT_DIR/server"

cd "$REPO_ROOT"

if [[ "$SKIP_MAVEN_BUILD" -eq 0 ]]; then
  echo "==> Cleaning stale dmn-lsp server JARs..."
  rm -f "$LSP_TARGET"/dmn-lsp-*-server.jar

  MVN_ARGS=(-pl dmn-lsp -am -DskipTests package)
  if [[ "$OFFLINE" -eq 1 ]]; then
    MVN_ARGS=(-o "${MVN_ARGS[@]}")
  fi
  echo "==> Building dmn-lsp shaded server JAR (mvn ${MVN_ARGS[*]})..."
  mvn "${MVN_ARGS[@]}"
fi

SERVER_JAR="$(ls -t "$LSP_TARGET"/dmn-lsp-*-server.jar 2>/dev/null | head -n 1 || true)"
if [[ -z "$SERVER_JAR" ]]; then
  echo "Error: No dmn-lsp-*-server.jar found in $LSP_TARGET. Re-run without --skip-maven-build." >&2
  exit 1
fi

echo "==> Bundling $(basename "$SERVER_JAR") into editors/vscode/server/..."
mkdir -p "$EXT_SERVER_DIR"
rm -f "$EXT_SERVER_DIR"/dmn-lsp-*.jar
cp "$SERVER_JAR" "$EXT_SERVER_DIR/"

cd "$EXT_DIR"

if [[ ! -d "$EXT_DIR/node_modules" ]]; then
  echo "==> Installing VS Code extension dependencies..."
  npm install
fi

echo "==> Compiling VS Code extension TypeScript..."
npm run compile

echo "==> Packaging .vsix..."
rm -f "$EXT_DIR"/dmn-decision-dsl-*.vsix
# Node 22.0-22.11 requires --experimental-require-module for @vscode/vsce's ESM parse5 dependency
NODE_VER="$(node -v 2>/dev/null || true)"
if [[ "$NODE_VER" =~ ^v22\.([0-9]|1[01])\. ]]; then
  NODE_OPTIONS="${NODE_OPTIONS:-} --experimental-require-module" npx --yes @vscode/vsce package
else
  npx --yes @vscode/vsce package
fi

VSIX="$(ls -t "$EXT_DIR"/dmn-decision-dsl-*.vsix | head -n 1)"
echo "==> Packaged: $VSIX"

if [[ "$SKIP_INSTALL" -eq 0 ]]; then
  if command -v "$CODE_CMD" >/dev/null 2>&1; then
    echo "==> Installing $(basename "$VSIX") into '$CODE_CMD'..."
    "$CODE_CMD" --install-extension "$VSIX" --force
    echo "==> Done! Reload VS Code (Ctrl+Shift+P -> Developer: Reload Window) and open a .decision file."
  else
    echo "Warning: '$CODE_CMD' CLI not found on PATH. Install manually from VSIX: $VSIX" >&2
  fi
fi
