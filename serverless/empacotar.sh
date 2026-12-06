#!/bin/sh
set -e
cd "$(dirname "$0")"
mkdir -p build
for funcao in gerar-comprovante consultar-comprovante; do
  python3 - "$funcao" <<'PY'
import sys, zipfile
funcao = sys.argv[1]
with zipfile.ZipFile(f"build/{funcao}.zip", "w", zipfile.ZIP_DEFLATED) as z:
    z.write(f"{funcao}/index.mjs", "index.mjs")
PY
  echo "build/$funcao.zip"
done
