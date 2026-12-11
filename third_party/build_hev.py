"""Rebuild the pinned hev library from vendored source; requires Python 3 and NDK r27c.
Usage: python third_party/build_hev.py --ndk <Android SDK>/ndk/27.2.12479018
No network downloads and no prebuilt native tools outside the supplied NDK.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / 'third_party' / 'hev-socks5-tunnel'
MANIFEST = ROOT / 'third_party' / 'hev-source-lock.json'
ABIS = ('arm64-v8a', 'x86_64')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--ndk', required=True, type=Path)
    args = parser.parse_args()
    ndk = args.ndk.resolve()
    properties = (ndk / 'source.properties').read_text()
    if '27.2.12479018' not in properties:
        raise SystemExit('This reproducible build requires NDK 27.2.12479018 (r27c).')
    lock = json.loads(MANIFEST.read_text(encoding='utf-8'))
    for name, expected in lock.get('patches', {}).items():
        if hashlib.sha256((MANIFEST.parent / name).read_bytes()).hexdigest() != expected:
            raise SystemExit('Integration patch hash mismatch: ' + name)
    for relative, expected in lock['files'].items():
        data = (SOURCE / relative).read_bytes()
        # Git may change source text line endings on Windows checkout.
        if hashlib.sha256(data.replace(b'\r\n', b'\n')).hexdigest() != expected:
            raise SystemExit('Vendored source hash mismatch: ' + relative)
    build_root = ROOT / 'build' / 'hev-native'
    build_root.mkdir(parents=True, exist_ok=True)
    # Retain each build directory for inspection; never delete previous outputs.
    work = Path(tempfile.mkdtemp(prefix='source-', dir=build_root))
    shutil.copytree(SOURCE, work, dirs_exist_ok=True, ignore=shutil.ignore_patterns('.git', 'obj', 'libs'))
    # Windows Git without symlink support checks symlinks out as path-text files.
    # Materialize ONLY the upstream symlinks recorded in the source lock.
    for relative, target in lock['symlinks'].items():
        dest = work / relative
        original = dest.parent / target
        data = original.resolve().read_bytes()
        if dest.is_symlink():
            dest.unlink()
        dest.write_bytes(data)
    executable = ndk / ('ndk-build.cmd' if os.name == 'nt' else 'ndk-build')
    command = [str(executable), '-C', str(work), 'NDK_PROJECT_PATH=.',
               'APP_BUILD_SCRIPT=Android.mk', 'NDK_APPLICATION_MK=Application.mk',
               'APP_ABI=' + ' '.join(ABIS), 'APP_PLATFORM=android-29',
               'APP_CFLAGS=-O3 -ffile-prefix-map=' + work.as_posix() + '=. -fdebug-prefix-map=' + str(work) + '=.',
               'APP_MODULES=hev-socks5-tunnel', 'REV_ID=' + lock['commits']['.'][:7], '-j8']
    environment = dict(os.environ, SOURCE_DATE_EPOCH='0')
    subprocess.run(command, check=True, shell=(os.name == 'nt'), env=environment)
    host = 'windows-x86_64' if os.name == 'nt' else ('darwin-x86_64' if os.sys.platform == 'darwin' else 'linux-x86_64')
    readelf = ndk / 'toolchains' / 'llvm' / 'prebuilt' / host / 'bin' / ('llvm-readelf.exe' if os.name == 'nt' else 'llvm-readelf')
    for abi in ABIS:
        library = work / 'libs' / abi / 'libhev-socks5-tunnel.so'
        headers = subprocess.check_output([str(readelf), '-lW', str(library)], text=True)
        loads = [line.split() for line in headers.splitlines() if line.strip().startswith('LOAD ')]
        if not loads or any(int(parts[-1], 16) < 16384 for parts in loads):
            raise SystemExit('ELF LOAD alignment below 16 KB: ' + abi)
        destination = ROOT / 'app' / 'src' / 'main' / 'jniLibs' / abi
        destination.mkdir(parents=True, exist_ok=True)
        shutil.copy2(library, destination / library.name)
        print(abi, hashlib.sha256(library.read_bytes()).hexdigest())
        print(headers)


if __name__ == '__main__':
    main()
