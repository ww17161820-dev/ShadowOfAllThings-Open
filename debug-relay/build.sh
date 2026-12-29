#!/bin/sh
set -eu

mkdir -p dist
cp server.js package.json run.sh dist/
chmod 755 dist/run.sh
test -f dist/server.js
test -f dist/run.sh
