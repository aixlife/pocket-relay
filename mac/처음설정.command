#!/bin/zsh
set -eu
cd "${0:A:h}"
if [[ ! -x PocketRead || ! -x Return || ! -d PocketLink.app ]]; then ./빌드.command; fi
exec /usr/bin/python3 -B setup_mac.py
