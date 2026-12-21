#!/usr/bin/env bash
# Usa el SLDB compartido o instala el del manifiesto dentro de third_party/.
# MANIFEST_URL y MANIFEST_BRANCH permiten usar un manifiesto remoto explícito.
set -euo pipefail
if python -c 'from sldb.api import PackageDeclaration; raise SystemExit("declared_models" not in PackageDeclaration.model_fields)' 2>/dev/null; then
  exit 0
fi
cd "$(dirname "$0")/../third_party"
if [ -n "${MANIFEST_URL:-}" ] || [ -n "${MANIFEST_BRANCH:-}" ]; then
  url="${MANIFEST_URL:-https://github.com/jpcosec/tutor_apoe.git}"
  upstream="$(git rev-parse --abbrev-ref --symbolic-full-name '@{upstream}' 2>/dev/null || true)"
  branch="${MANIFEST_BRANCH:-${upstream#*/}}"
  branch="${branch:-main}"
  manifest=third_party/manifest.xml
else
  # Igual que la imagen Docker, parte del manifiesto de este checkout.
  manifest_dir="$(mktemp -d)"
  trap 'rm -rf "$manifest_dir"' EXIT
  cp manifest.xml "$manifest_dir/manifest.xml"
  git -C "$manifest_dir" init -q -b main
  git -C "$manifest_dir" add manifest.xml
  git -C "$manifest_dir" -c user.name="Tutor APOE" -c user.email=tutor-apoe@localhost commit -qm manifest
  url="$manifest_dir"
  branch=main
  manifest=manifest.xml
fi
repo init -u "$url" -b "$branch" -m "$manifest" --depth=1 --no-repo-verify
repo sync -j2
python -m pip install -e sldb
