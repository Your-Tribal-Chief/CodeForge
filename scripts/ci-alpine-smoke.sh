#!/bin/sh
# Runs inside an alpine container in CI. Uses the app's own install script, then checks that code-server
# serves the workbench, that Open VSX extensions install, and that the AI CLIs install and run on musl.
set -u
note() { echo "::notice title=$1::$2"; }
fail() { echo "::error title=$1::$2"; }
flat() { tail -n "${2:-15}" "$1" | tr '\n' '|' | cut -c1-1500; }
echo "Alpine $(cat /etc/alpine-release) $(uname -m)"
if ! sh /repo/app/src/main/assets/scripts/install-code-server.sh > /tmp/install.log 2>&1; then
  tail -n 80 /tmp/install.log; fail "code-server install" "$(flat /tmp/install.log 25)"; exit 1
fi
note "code-server" "$(code-server --version | head -n1) on Alpine $(cat /etc/alpine-release), node $(node --version); $(grep -o 'installed (.*)' /tmp/install.log | tail -n1)"
export EXTENSIONS_GALLERY='{"serviceUrl":"https://open-vsx.org/vscode/gallery","itemUrl":"https://open-vsx.org/vscode/item"}'
code-server --bind-addr 127.0.0.1:8099 --auth none --disable-telemetry --disable-update-check --disable-workspace-trust /root > /tmp/cs.log 2>&1 &
ok=""
for i in $(seq 1 90); do if curl -fsS http://127.0.0.1:8099/healthz >/dev/null 2>&1; then ok=1; break; fi; sleep 2; done
if [ -n "$ok" ]; then note "healthz" "$(curl -fsS http://127.0.0.1:8099/healthz)"; else fail "code-server start" "$(flat /tmp/cs.log 20)"; exit 1; fi
if curl -fsSL http://127.0.0.1:8099/ | grep -qi "workbench"; then note "workbench" "VS Code workbench HTML served"; else fail "workbench" "root page did not contain the workbench"; fi
for ext in esbenp.prettier-vscode llvm-vs-code-extensions.vscode-clangd saoudrizwan.claude-dev; do
  if code-server --install-extension "$ext" > /tmp/ext.log 2>&1; then note "extension" "$ext installed from Open VSX"; else fail "extension $ext" "$(flat /tmp/ext.log 6)"; fi
done
apk add --no-cache ripgrep libgcc libstdc++ > /dev/null
for p in @anthropic-ai/claude-code:claude @openai/codex:codex @google/gemini-cli:gemini; do
  pkg=${p%%:*}; bin=${p##*:}
  if npm install -g --unsafe-perm "$pkg" > /tmp/npm.log 2>&1; then
    v=$(USE_BUILTIN_RIPGREP=0 timeout 60 "$bin" --version 2>&1 | head -n2 | tr '\n' ' ')
    if [ -n "$v" ] && ! echo "$v" | grep -qi "error\|not found"; then note "$bin" "$pkg -> $v"; else fail "$bin" "installed but --version failed: $v"; fi
  else
    fail "$bin" "npm install failed: $(flat /tmp/npm.log 6)"
  fi
done
kill %1 2>/dev/null || true
