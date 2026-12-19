#!/bin/zsh
set -eu
cd "${0:A:h}"
mkdir -p PocketLink.app/Contents/MacOS
cp Info.plist PocketLink.app/Contents/
swiftc -O main.swift Reader/Sources/OsmoticCore/DUML/*.swift -o PocketLink.app/Contents/MacOS/PocketLink
swiftc -O Return.swift -o Return
swift build --package-path Reader --scratch-path build -c release
cp build/release/PocketRead PocketRead
for item in PocketLink.app Return PocketRead; do
  codesign -fs - "$item"
  codesign --verify "$item"
done
/usr/bin/python3 -B -m unittest test_pocket
