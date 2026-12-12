#!/usr/bin/env bash
# Recreates third_party/lwip from the pinned upstream release plus lwip-transparent.patch.
set -euo pipefail

tag=STABLE-2_2_1_RELEASE
sha256=ce0b7461c0ad9602c376f0bf07c5eb7253b48c7bf66f011c6bf3e2a96731c539
dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/third_party"

# Staged next to the target, so a failed download or patch leaves the existing tree intact.
tmp="$(mktemp -d "$dir/.lwip.XXXXXX")"
trap 'rm -rf "$tmp"' EXIT

curl -fsSL --retry 3 -o "$tmp/lwip.tar.gz" "https://github.com/lwip-tcpip/lwip/archive/refs/tags/$tag.tar.gz"
echo "$sha256  $tmp/lwip.tar.gz" | sha256sum -c --quiet -

mkdir "$tmp/lwip"
tar -xzf "$tmp/lwip.tar.gz" -C "$tmp/lwip" --strip-components=1 \
  "lwip-$tag/src/core" "lwip-$tag/src/include" "lwip-$tag/COPYING"
patch -d "$tmp/lwip" -p1 --fuzz=0 --no-backup-if-mismatch < "$dir/lwip-transparent.patch"

rm -rf "$dir/lwip"
mv "$tmp/lwip" "$dir/lwip"
