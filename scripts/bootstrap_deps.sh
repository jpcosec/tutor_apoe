#!/usr/bin/env bash
# Usa el SLDB compartido o instala el del manifiesto dentro de third_party/.
# Variables: MANIFEST_URL (por defecto, el remoto de este repo), MANIFEST_BRANCH (por
# defecto, la rama remota que sigue este checkout, p.ej. dev en un worktree salido de
# origin/dev; si no sigue ninguna, main). Así el manifiesto que se usa es el de la rama
# en la que se trabaja, no el de main.
set -euo pipefail
if python -c 'from sldb.api import PackageDeclaration; raise SystemExit("declared_models" not in PackageDeclaration.model_fields)' 2>/dev/null; then
  exit 0
fi
cd "$(dirname "$0")/../third_party"
url="${MANIFEST_URL:-https://github.com/jpcosec/tutor_apoe.git}"
upstream="$(git rev-parse --abbrev-ref --symbolic-full-name '@{upstream}' 2>/dev/null || true)"
branch="${MANIFEST_BRANCH:-${upstream#*/}}"
branch="${branch:-main}"
echo "bootstrap_deps: manifiesto de la rama ${branch}"
[ -d .repo ] || repo init -u "$url" -b "$branch" -m third_party/manifest.xml --depth=1 --no-repo-verify
repo sync -j2
python -m pip install -e sldb
