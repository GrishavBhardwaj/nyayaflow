#!/usr/bin/env bash
# Rebuilds the law library from the official files: download, check fingerprints, cut into passages, work out search vectors.
# Only needed when law is added. A new library needs a new file name and a new Java migration; never change one already loaded.
set -euo pipefail
cd "$(dirname "$0")/.."
export MSYS_NO_PATHCONV=1
here=$(pwd -W 2>/dev/null || pwd)
law=backend/src/main/resources/law
mkdir -p legal_data/files legal_data/work/xml $law
docker run --rm -v "$here:/w" -w /w/legal_data node:24-alpine node fetch.mjs
docker run --rm -u 0 -v "$here/legal_data:/w" --entrypoint sh nyayaflow-backend -c 'cd /w/files; ls *.pdf | sed s/.pdf// | xargs -P 8 -I{} pdftohtml -xml -i -hidden -q {}.pdf ../work/xml/{}
  mkdir -p ../work/hi && cd ../work/hi && pdftoppm -r 200 -gray ../../files/ni-hi.pdf p && ls p-*.pgm | sed s/.pgm// | OMP_THREAD_LIMIT=1 xargs -P 8 -I{} tesseract {}.pgm {} -l hin --psm 6 tsv quiet && rm p-*.pgm'
docker run --rm -v "$here:/w" -w /w/legal_data node:24-alpine sh -c "node hindi.mjs && node extract.mjs work/xml work/library.jsonl --report && gzip -9 -n -c work/library.jsonl > ../$law/library-2026-12.jsonl.gz"
docker build -q -f backend/Dockerfile --target build -t nyayaflow-vectors . >/dev/null
docker run --rm -v "$here/$law:/out" nyayaflow-vectors sh -c 'java -cp target/app.jar -Dloader.main=nyayaflow.Library org.springframework.boot.loader.launch.PropertiesLauncher /model /out/vectors-2026-12.bin'
