#!/bin/sh
# Installs code-server (Code OSS in the browser) into the Alpine (musl) environment.
# Shared by the app (CodeServerManager) and CI (alpine smoke test), so CI tests exactly what phones run.
set -eu
log() { echo "[CodeForge] $*"; }

log "Installing Node.js and build tools (needs internet)..."
apk update
apk add --no-cache nodejs npm python3 make g++ krb5-dev bash git ripgrep libstdc++ curl

NODE_MAJOR=$(node -p 'process.versions.node.split(".")[0]')
log "Node $(node --version), npm $(npm --version)"
npm config set fund false >/dev/null 2>&1 || true
npm config set audit false >/dev/null 2>&1 || true

# code-server's postinstall pins one Node major; Alpine ships its own. FORCE_NODE_VERSION accepts ours.
log "Installing code-server from npm (builds native modules; can take 5-15 minutes on a phone)..."
if FORCE_NODE_VERSION="$NODE_MAJOR" npm install -g --unsafe-perm code-server; then
  log "code-server $(code-server --version | head -n1) installed (npm)."
  exit 0
fi

# Fallback: official standalone release (bundles a glibc Node) running on Alpine's glibc shim.
log "npm install failed; trying the standalone release with gcompat..."
apk add --no-cache gcompat libc6-compat
case "$(uname -m)" in
  aarch64) ARCH=arm64 ;;
  x86_64) ARCH=amd64 ;;
  *) log "Unsupported CPU: $(uname -m)"; exit 1 ;;
esac
VER=$(curl -fsSL https://api.github.com/repos/coder/code-server/releases/latest | sed -n 's/.*"tag_name": *"v\([^"]*\)".*/\1/p' | head -n1)
[ -n "$VER" ] || { log "Could not look up the latest code-server release"; exit 1; }
mkdir -p /opt
curl -fsSL "https://github.com/coder/code-server/releases/download/v$VER/code-server-$VER-linux-$ARCH.tar.gz" | tar -xz -C /opt
rm -rf /opt/code-server && mv "/opt/code-server-$VER-linux-$ARCH" /opt/code-server
ln -sf /opt/code-server/bin/code-server /usr/local/bin/code-server
code-server --version
log "code-server $VER installed (standalone + gcompat)."
