#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
src=app/src/main/java/cn/edc/flash
javac -encoding UTF-8 -d "$work" "$src"/{FirmwareImage,EspFlasher}.java test/FlashRegression.java
java -Xmx384m -cp "$work" cn.edc.flash.FlashRegression "$work" "$@"
