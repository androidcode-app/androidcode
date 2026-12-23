#!/bin/sh
set -e
here=$(cd "$(dirname "$0")" && pwd)
base=https://dl-cdn.alpinelinux.org/alpine/v3.22/main/aarch64
out="$here/../app/src/main/jniLibs/arm64-v8a"
mkdir -p "$here/dl" "$out"
fetch() {
    [ -f "$here/dl/$1" ] || curl -fsSL -o "$here/dl/$1" "$base/$1"
    echo "$2  $here/dl/$1" | sha256sum -c - >/dev/null
}
fetch musl-1.2.5-r13.apk d616c430bcbe0bf452b7f6ea2669f2cad14e85644a7599f4f495115d021742ef
fetch libstdc++-14.2.0-r6.apk 0d2f054057a4f932e985a129eccb79908b40964185139a0a609aed3032aba064
fetch libgcc-14.2.0-r6.apk ba1835eec3ad8a120efd3d5020e561d53553a0513763a08f509e3ce6d4baa9ca
tmp=$(mktemp -d)
for a in musl-1.2.5-r13 libstdc++-14.2.0-r6 libgcc-14.2.0-r6; do tar xzf "$here/dl/$a.apk" -C "$tmp" 2>/dev/null; done
python3 - "$tmp/lib/ld-musl-aarch64.so.1" "$out/libldmusl.so" <<'PY'
import sys
d = open(sys.argv[1], 'rb').read()
a, b = b'/etc/resolv.conf', b'/proc/self/fd//9'
assert len(a) == len(b) and d.count(a) == 1
open(sys.argv[2], 'wb').write(d.replace(a, b))
PY
cp -L "$tmp/usr/lib/libstdc++.so.6" "$out/libacstdcxx.so"
cp -L "$tmp/usr/lib/libgcc_s.so.1" "$out/libacgcc.so"
rm -rf "$tmp"
for s in opencode claude root; do cp "$here/scripts/$s.sh" "$out/lib$s.so"; done
chmod +x "$out/"*.so
ls -la "$out"
