#!/bin/bash
set -eu
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
# Compile the actual pure model declarations without UIKit or a signing identity.
{
  echo 'import Foundation'
  sed -n '/^struct ToolActivity:/,/^}/p' ios/Hermes/Models/Models.swift
  sed -n '/^struct AuthTokens:/,/^}/p' ios/Hermes/Networking/NativeSignIn.swift
} > "$tmp/Types.swift"
cp tests/mobile.swift "$tmp/main.swift"
swiftc "$tmp/main.swift" "$tmp/Types.swift" ios/Hermes/Models/{JSONValue,Artifacts}.swift ios/Hermes/App/ServerSettings.swift -o "$tmp/check"
"$tmp/check"
