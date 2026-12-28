#!/bin/bash
# Cross-compiles cffi and curl_cffi for Android and optionally packs them into
# app/src/main/jniLibs/<abi>/libpython.zip.so.
#
# Uses upstream lexiforest/curl-impersonate's prebuilt static libcurl-impersonate.a
# (BoringSSL + nghttp2 + nghttp3 + ngtcp2 + brotli + zlib + zstd + patched libcurl),
# links libc++ statically via NDK r28c (so no 2 MB libc++_shared.so needs to be bundled),
# and pulls ABI-matched Python 3.14 + libffi headers from Termux's package repo (matching
# the Termux-built Python runtime in ytdlnis-packages).
#
# Usage (in Linux / Ubuntu WSL2):
#   bash tools/build-curl-cffi.sh                  # build & verify armeabi-v7a only
#   bash tools/build-curl-cffi.sh --pack           # build, verify & pack armeabi-v7a
#   bash tools/build-curl-cffi.sh --pack arm64-v8a # build, verify & pack arm64-v8a
#
# Needs: Android NDK r28c at $NDK (default /tmp/ndk-linux/android-ndk-r28c),
# python3 (3.14+ with compression.zstd, or zstandard installed), curl, tar, ar.
set -euo pipefail

NDK="${NDK:-/tmp/ndk-linux/android-ndk-r28c}"
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
API=24

CFFI_VER="2.0.0"
CURL_CFFI_VER="0.17.1"
CURL_IMPERSONATE_VER="2.4.2"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
ROOT="$HOME/curl-cffi-build"
DL="$ROOT/dl"
OUT_ROOT="$ROOT/out"

PACK=0
ABIS=()
for arg in "$@"; do
  case "$arg" in
    --pack) PACK=1 ;;
    armeabi-v7a|arm64-v8a|x86_64) ABIS+=("$arg") ;;
    *) echo "Unknown argument: $arg" >&2; exit 2 ;;
  esac
done
[ "${#ABIS[@]}" -eq 0 ] && ABIS=("armeabi-v7a")

[ -d "$TOOLCHAIN" ] || { echo "NDK toolchain not found at $TOOLCHAIN" >&2; exit 1; }
mkdir -p "$DL" "$OUT_ROOT"

# 1. Host venv with cffi==$CFFI_VER (only needed to run ffibuilder.emit_c_code()).
VENV="$ROOT/venv"
if [ ! -x "$VENV/bin/python" ] || ! "$VENV/bin/python" -c "import cffi; assert cffi.__version__ == '$CFFI_VER'" 2>/dev/null; then
  echo "Setting up host Python venv with cffi==$CFFI_VER..."
  rm -rf "$VENV"
  python3 -m venv "$VENV"
  "$VENV/bin/pip" install --quiet --upgrade pip
  "$VENV/bin/pip" install --quiet "cffi==$CFFI_VER"
fi

# 2. Download shared source archives once.
CFFI_TAR="$DL/cffi-$CFFI_VER.tar.gz"
if [ ! -f "$CFFI_TAR" ]; then
  echo "Downloading cffi $CFFI_VER source..."
  CFFI_URL="$(python3 -c "
import json, urllib.request
d = json.loads(urllib.request.urlopen('https://pypi.org/pypi/cffi/$CFFI_VER/json').read())
for u in d['urls']:
    if u['packagetype'] == 'sdist':
        print(u['url']); break
")"
  curl -fsSL --retry 5 -o "$CFFI_TAR" "$CFFI_URL"
fi

CURL_CFFI_TAR="$DL/curl_cffi-v$CURL_CFFI_VER.tar.gz"
if [ ! -f "$CURL_CFFI_TAR" ]; then
  echo "Downloading curl_cffi v$CURL_CFFI_VER source..."
  curl -fsSL --retry 5 -o "$CURL_CFFI_TAR" \
    "https://github.com/lexiforest/curl_cffi/archive/refs/tags/v$CURL_CFFI_VER.tar.gz"
fi

fetch_termux_headers() {
  local TARCH=$1 DEST=$2
  [ -f "$DEST/include/python3.14/Python.h" ] && [ -f "$DEST/include/ffi.h" ] && return 0
  echo "Fetching Termux ($TARCH) python + libffi headers..."
  rm -rf "$DEST" && mkdir -p "$DEST/tmp"
  local PKG_LIST="$DL/termux-$TARCH-Packages"
  if [ ! -f "$PKG_LIST" ]; then
    curl -fsSL --retry 5 -o "$PKG_LIST" \
      "https://packages.termux.dev/apt/termux-main/dists/stable/main/binary-$TARCH/Packages"
  fi
  local PKGS
  PKGS="$(python3 - "$PKG_LIST" << 'PY'
import sys
cur = {}
found = {}
with open(sys.argv[1], "r", encoding="utf-8", errors="replace") as f:
    for line in f:
        line = line.rstrip("\n")
        if not line:
            pkg = cur.get("Package")
            if pkg in ("python", "libffi"):
                found[pkg] = cur.get("Filename", "")
            cur = {}
        elif ": " in line:
            k, v = line.split(": ", 1)
            cur[k] = v
for k in ("python", "libffi"):
    if k not in found or not found[k]:
        raise SystemExit(f"Missing {k} in Termux Packages")
    print(f"{k} {found[k]}")
PY
)"
  while read -r pkg rel; do
    local deb="$DL/$(basename "$rel")"
    if [ ! -f "$deb" ]; then
      curl -fsSL --retry 5 -o "$deb" "https://packages.termux.dev/apt/termux-main/$rel"
    fi
    rm -rf "$DEST/tmp/$pkg" && mkdir -p "$DEST/tmp/$pkg"
    (cd "$DEST/tmp/$pkg" && ar x "$deb" && tar xf data.tar.*)
    cp -a "$DEST/tmp/$pkg/data/data/com.termux/files/usr/include" "$DEST/"
  done <<< "$PKGS"
  rm -rf "$DEST/tmp"
}

build_one() {
  local ABI=$1 TRIPLE=$2 SYSROOT_TRIPLE=$3 CURL_ARCH=$4 TARCH=$5 SOABI=$6 ARCH_CFLAGS=$7 EXPECTED_CLASS=$8 EXPECTED_MACH=$9

  local CC="$TOOLCHAIN/bin/${TRIPLE}${API}-clang"
  local CXX="$TOOLCHAIN/bin/${TRIPLE}${API}-clang++"
  local STRIP="$TOOLCHAIN/bin/llvm-strip"
  local READELF="$TOOLCHAIN/bin/llvm-readelf"
  local NM="$TOOLCHAIN/bin/llvm-nm"
  local RUNTIME_ZST="$REPO_ROOT/app/src/main/jniLibs/$ABI/libpython.zip.so"
  [ -f "$RUNTIME_ZST" ] || { echo "Missing runtime archive: $RUNTIME_ZST" >&2; exit 1; }

  local BUILD="$ROOT/work-$ABI"
  local STAGE="$OUT_ROOT/$ABI/site-packages"
  local HDRS="$ROOT/headers-$TARCH"
  local LIBCURL_TAR="$DL/libcurl-impersonate-v$CURL_IMPERSONATE_VER.$CURL_ARCH-linux-android.tar.gz"

  echo "=========================================="
  echo "Building cffi $CFFI_VER + curl_cffi $CURL_CFFI_VER for $ABI"
  echo "=========================================="

  if [ ! -f "$LIBCURL_TAR" ]; then
    echo "Downloading libcurl-impersonate v$CURL_IMPERSONATE_VER ($CURL_ARCH-linux-android)..."
    curl -fsSL --retry 5 -o "$LIBCURL_TAR" \
      "https://github.com/lexiforest/curl-impersonate/releases/download/v$CURL_IMPERSONATE_VER/libcurl-impersonate-v$CURL_IMPERSONATE_VER.$CURL_ARCH-linux-android.tar.gz"
  fi

  fetch_termux_headers "$TARCH" "$HDRS"

  rm -rf "$BUILD" "$STAGE"
  mkdir -p "$BUILD/runtime-libs" "$BUILD/libcurl" "$BUILD/src" "$STAGE"

  # Extract exact runtime shared libs we link against (libpython3.14.so, libffi.so).
  python3 - "$RUNTIME_ZST" "$BUILD/runtime-libs" << 'PY'
import io, os, sys, tarfile
try:
    import compression.zstd as _zstd
    decompress = _zstd.decompress
except ImportError:
    import zstandard
    decompress = lambda b: zstandard.ZstdDecompressor().decompress(b, max_output_size=1 << 31)

raw = decompress(open(sys.argv[1], "rb").read())
out_dir = sys.argv[2]
with tarfile.open(fileobj=io.BytesIO(raw), mode="r:") as tf:
    for name in ("usr/lib/libpython3.14.so", "usr/lib/libffi.so"):
        ti = tf.getmember(name)
        with open(os.path.join(out_dir, os.path.basename(name)), "wb") as wf:
            wf.write(tf.extractfile(ti).read())
PY

  tar xf "$LIBCURL_TAR" -C "$BUILD/libcurl"
  tar xf "$CFFI_TAR" -C "$BUILD/src"
  tar xf "$CURL_CFFI_TAR" -C "$BUILD/src"

  local CFFI_SRC="$BUILD/src/cffi-$CFFI_VER"
  local CURL_SRC="$BUILD/src/curl_cffi-$CURL_CFFI_VER"

  # ------------------------------------------------------------------
  # A. Cross-compile cffi's _cffi_backend.<SOABI>.so
  # ------------------------------------------------------------------
  local CFFI_SO="$STAGE/_cffi_backend.$SOABI.so"
  echo "Compiling _cffi_backend.$SOABI.so..."
  "$CC" \
    $ARCH_CFLAGS -O2 -fPIC -shared \
    -DHAVE_SYS_UN_H=1 \
    -I"$HDRS/include/python3.14" \
    -I"$HDRS/include" \
    -I"$CFFI_SRC/src/c" \
    "$CFFI_SRC/src/c/_cffi_backend.c" \
    -L"$BUILD/runtime-libs" \
    -lpython3.14 -lffi -ldl -lm \
    -Wl,-z,max-page-size=16384 \
    -o "$CFFI_SO"
  "$STRIP" --strip-unneeded "$CFFI_SO"

  # Stage pure-Python cffi package + dist-info metadata.
  cp -a "$CFFI_SRC/src/cffi" "$STAGE/cffi"
  find "$STAGE/cffi" -name "__pycache__" -exec rm -rf {} +
  local CFFI_DIST="$STAGE/cffi-$CFFI_VER.dist-info"
  mkdir -p "$CFFI_DIST"
  cat > "$CFFI_DIST/METADATA" << EOF
Metadata-Version: 2.1
Name: cffi
Version: $CFFI_VER
Summary: Foreign Function Interface for Python calling C code.
EOF
  cat > "$CFFI_DIST/WHEEL" << EOF
Wheel-Version: 1.0
Generator: build-curl-cffi.sh
Root-Is-Purelib: false
Tag: $SOABI-android_${API}_${ABI//-/_}
EOF
  printf "_cffi_backend\ncffi\n" > "$CFFI_DIST/top_level.txt"

  # ------------------------------------------------------------------
  # B. Generate curl_cffi/_wrapper.c with host cffi and cross-compile
  #    curl_cffi/_wrapper.abi3.so statically linked with libcurl-impersonate.a
  #    and NDK libc++_static.a (no libc++_shared.so needed at runtime).
  # ------------------------------------------------------------------
  echo "Generating curl_cffi/_wrapper.c..."
  "$VENV/bin/python" - "$CURL_SRC" "$BUILD/_wrapper.c" << 'PY'
import sys
from pathlib import Path
from cffi import FFI

root = Path(sys.argv[1])
out_c = sys.argv[2]
ffi = FFI()
ffi.set_source("curl_cffi._wrapper", '#include "shim.h"')
ffi.cdef((root / "ffi/cdef.c").read_text(encoding="utf-8"))
ffi.emit_c_code(out_c)
PY

  cp -a "$CURL_SRC/curl_cffi" "$STAGE/curl_cffi"
  find "$STAGE/curl_cffi" -name "__pycache__" -exec rm -rf {} +
  find "$STAGE/curl_cffi" -name "*.pyi" -delete

  local WRAPPER_SO="$STAGE/curl_cffi/_wrapper.abi3.so"
  echo "Compiling curl_cffi/_wrapper.abi3.so..."
  "$CC" \
    $ARCH_CFLAGS -O2 -fPIC -c \
    -DPy_LIMITED_API=0x030a0000 \
    -I"$HDRS/include/python3.14" \
    -I"$CURL_SRC/ffi" \
    -I"$BUILD/libcurl/include" \
    "$BUILD/_wrapper.c" \
    -o "$BUILD/_wrapper.o"

  "$CC" \
    $ARCH_CFLAGS -O2 -fPIC -c \
    -I"$CURL_SRC/ffi" \
    -I"$BUILD/libcurl/include" \
    "$CURL_SRC/ffi/shim.c" \
    -o "$BUILD/shim.o"

  "$CXX" \
    $ARCH_CFLAGS -O2 -fPIC -shared \
    -static-libstdc++ \
    "$BUILD/_wrapper.o" "$BUILD/shim.o" \
    -Wl,--whole-archive "$BUILD/libcurl/libcurl-impersonate.a" -Wl,--no-whole-archive \
    -Wl,--exclude-libs,ALL \
    -Wl,-z,max-page-size=16384 \
    -L"$BUILD/runtime-libs" \
    -lpython3.14 -lm -ldl \
    -o "$WRAPPER_SO"
  "$STRIP" --strip-unneeded "$WRAPPER_SO"

  # Stage curl_cffi dist-info metadata (curl_cffi/__version__.py reads Summary + Version).
  local CURL_DIST="$STAGE/curl_cffi-$CURL_CFFI_VER.dist-info"
  mkdir -p "$CURL_DIST"
  cat > "$CURL_DIST/METADATA" << EOF
Metadata-Version: 2.1
Name: curl_cffi
Version: $CURL_CFFI_VER
Summary: libcurl ffi bindings for Python, with magic support for impersonating browsers.
EOF
  cat > "$CURL_DIST/WHEEL" << EOF
Wheel-Version: 1.0
Generator: build-curl-cffi.sh
Root-Is-Purelib: false
Tag: cp310-abi3-android_${API}_${ABI//-/_}
EOF
  printf "curl_cffi\n" > "$CURL_DIST/top_level.txt"

  # ------------------------------------------------------------------
  # C. Verify ELF architecture, NEEDED libs, PyInit exports, and every
  #    undefined symbol against API-24 sysroot + bundled runtime libs.
  # ------------------------------------------------------------------
  echo "Verifying compiled binaries for $ABI..."
  python3 - "$READELF" "$NM" "$TOOLCHAIN/sysroot/usr/lib/$SYSROOT_TRIPLE/$API" \
    "$BUILD/runtime-libs" "$CFFI_SO" "$WRAPPER_SO" "$EXPECTED_CLASS" "$EXPECTED_MACH" << 'PY'
import os, subprocess, sys

readelf, nm, sysroot_api, rt_libs, cffi_so, wrapper_so, exp_class, exp_mach = sys.argv[1:]

def defined_dynsyms(path):
    out = subprocess.check_output([nm, "-D", "--defined-only", path], text=True)
    syms = set()
    for line in out.splitlines():
        parts = line.strip().split()
        if len(parts) >= 3:
            syms.add(parts[-1].split("@")[0])
    return syms

def undefined_dynsyms(path):
    out = subprocess.check_output([nm, "-D", "-u", path], text=True)
    syms = set()
    for line in out.splitlines():
        parts = line.strip().split()
        if len(parts) >= 2 and parts[-2] == "U":
            syms.add(parts[-1].split("@")[0])
    return syms

allowed_needed = {"libpython3.14.so", "libffi.so", "libc.so", "libm.so", "libdl.so"}
available = set()
for p in (
    os.path.join(rt_libs, "libpython3.14.so"),
    os.path.join(rt_libs, "libffi.so"),
    os.path.join(sysroot_api, "libc.so"),
    os.path.join(sysroot_api, "libm.so"),
    os.path.join(sysroot_api, "libdl.so"),
):
    available |= defined_dynsyms(p)

for so, init_sym in ((cffi_so, "PyInit__cffi_backend"), (wrapper_so, "PyInit__wrapper")):
    hdr = subprocess.check_output([readelf, "-h", so], text=True)
    assert f"Class:                             {exp_class}" in hdr or exp_class in hdr, f"{so}: wrong ELF class\n{hdr}"
    assert exp_mach in hdr, f"{so}: wrong ELF machine\n{hdr}"
    dyn = subprocess.check_output([readelf, "-d", so], text=True)
    needed = []
    for line in dyn.splitlines():
        if "(NEEDED)" in line and "[" in line:
            needed.append(line.split("[", 1)[1].split("]", 1)[0])
    extra = set(needed) - allowed_needed
    assert not extra, f"{so}: unexpected NEEDED libs: {extra}"
    exported = defined_dynsyms(so)
    assert init_sym in exported, f"{so}: missing export {init_sym}"
    undef = undefined_dynsyms(so)
    missing = sorted(undef - available)
    assert not missing, f"{so}: unresolved symbols at API 24: {missing[:30]}"
    size_mb = os.path.getsize(so) / 1048576
    print(f"  OK {os.path.basename(so)}: {size_mb:.2f} MB | NEEDED={needed} | {len(undef)} imports all resolved")
PY

  # ------------------------------------------------------------------
  # D. Optionally pack into jniLibs/<abi>/libpython.zip.so (zstd tar)
  # ------------------------------------------------------------------
  if [ "$PACK" -eq 1 ]; then
    echo "Packing into $RUNTIME_ZST..."
    python3 - "$RUNTIME_ZST" "$STAGE" << 'PY'
import io, os, sys, tarfile

try:
    import compression.zstd as _zstd
    def decompress(b):
        return _zstd.decompress(b)
    def compress(b):
        opts = {
            _zstd.CompressionParameter.compression_level: 22,
            _zstd.CompressionParameter.window_log: 24,
        }
        return _zstd.compress(b, options=opts)
except ImportError:
    import zstandard
    def decompress(b):
        return zstandard.ZstdDecompressor().decompress(b, max_output_size=1 << 31)
    def compress(b):
        params = zstandard.ZstdCompressionParameters.from_level(22, window_log=24, source_size=len(b))
        return zstandard.ZstdCompressor(compression_params=params).compress(b)

rt_path, stage_dir = sys.argv[1], sys.argv[2]
before_size = os.path.getsize(rt_path)
raw_in = decompress(open(rt_path, "rb").read())

site_prefix = "usr/lib/python3.14/site-packages/"
drop_prefixes = (
    site_prefix + "_cffi_backend",
    site_prefix + "cffi/",
    site_prefix + "cffi-",
    site_prefix + "curl_cffi/",
    site_prefix + "curl_cffi-",
    site_prefix + "curl_cffi.libs/",
)
drop_exact = {site_prefix + "cffi", site_prefix + "curl_cffi", site_prefix + "curl_cffi.libs"}

buf = io.BytesIO()
kept = 0
added = 0
with tarfile.open(fileobj=io.BytesIO(raw_in), mode="r:") as tin, \
     tarfile.open(fileobj=buf, mode="w", format=tarfile.USTAR_FORMAT) as tout:
    for ti in tin.getmembers():
        n = ti.name.rstrip("/")
        if n in drop_exact or any(n.startswith(p) for p in drop_prefixes):
            continue
        if ti.isfile():
            data = tin.extractfile(ti).read()
            new = tarfile.TarInfo(ti.name)
            new.mtime = 0
            new.mode = ti.mode
            new.size = len(data)
            tout.addfile(new, io.BytesIO(data))
        else:
            new = tarfile.TarInfo(ti.name)
            new.mtime = 0
            new.mode = ti.mode
            new.type = ti.type
            new.linkname = ti.linkname
            tout.addfile(new)
        kept += 1

    for dirpath, dirnames, filenames in os.walk(stage_dir):
        dirnames.sort()
        filenames.sort()
        rel_dir = os.path.relpath(dirpath, stage_dir)
        if rel_dir != ".":
            tname = site_prefix + rel_dir.replace(os.sep, "/")
            ti = tarfile.TarInfo(tname)
            ti.type = tarfile.DIRTYPE
            ti.mode = 0o755
            ti.mtime = 0
            tout.addfile(ti)
            added += 1
        for fn in filenames:
            full = os.path.join(dirpath, fn)
            rel = os.path.relpath(full, stage_dir).replace(os.sep, "/")
            data = open(full, "rb").read()
            ti = tarfile.TarInfo(site_prefix + rel)
            ti.mode = 0o755 if fn.endswith(".so") else 0o644
            ti.mtime = 0
            ti.size = len(data)
            tout.addfile(ti, io.BytesIO(data))
            added += 1

packed = compress(buf.getvalue())
tmp = rt_path + ".tmp"
with open(tmp, "wb") as f:
    f.write(packed)
os.replace(tmp, rt_path)
print(f"  Packed {rt_path}: {before_size/1048576:.2f} -> {len(packed)/1048576:.2f} MB "
      f"(kept {kept}, added {added} entries)")
PY
  fi
}

for abi in "${ABIS[@]}"; do
  case "$abi" in
    armeabi-v7a)
      build_one armeabi-v7a \
        armv7a-linux-androideabi arm-linux-androideabi \
        armv7 arm cpython-314-arm-linux-androideabi \
        "-march=armv7-a -mfloat-abi=softfp -mfpu=vfpv3-d16 -mthumb" \
        ELF32 "Machine:                           ARM"
      ;;
    arm64-v8a)
      build_one arm64-v8a \
        aarch64-linux-android aarch64-linux-android \
        aarch64 aarch64 cpython-314-aarch64-linux-android \
        "" \
        ELF64 "Machine:                           AArch64"
      ;;
    x86_64)
      build_one x86_64 \
        x86_64-linux-android x86_64-linux-android \
        x86_64 x86_64 cpython-314-x86_64-linux-android \
        "" \
        ELF64 "Machine:                           Advanced Micro Devices X86-64"
      ;;
  esac
done
echo "DONE"
