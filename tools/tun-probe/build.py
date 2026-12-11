#!/usr/bin/env python3
"""Offline Android SDK 36 build. Outputs stay in repository build/tun-probe."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[2]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--sdk', default=os.environ.get('ANDROID_SDK_ROOT') or os.environ.get('ANDROID_HOME') or str(Path.home() / 'AppData/Local/Android/Sdk'))
    parser.add_argument('--build-tools', default='36.0.0')
    options = parser.parse_args()
    sdk = Path(options.sdk)
    tools = sdk / 'build-tools' / options.build_tools
    android = sdk / 'platforms/android-36/android.jar'
    out = ROOT / 'build/tun-probe'
    out.mkdir(parents=True, exist_ok=True)
    classes = out / 'classes'
    dex = out / 'dex'
    for directory in (classes, dex):
        if directory.exists():
            shutil.rmtree(directory)
        directory.mkdir()
    def run(*args):
        subprocess.run([str(x) for x in args], check=True)
    def jdk(name):
        found = shutil.which(name)
        if found:
            return found
        return Path(os.environ['JAVA_HOME']) / 'bin' / (name + '.exe')
    exe = '.exe' if os.name == 'nt' else ''
    source = ROOT / 'tools/tun-probe'
    run(jdk('javac'), '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-bootclasspath', android, '-d', classes, *sorted(source.glob('src/**/*.java')))
    classjar = out / 'classes.jar'
    with zipfile.ZipFile(classjar, 'w', zipfile.ZIP_DEFLATED) as jar:
        for item in sorted(classes.rglob('*.class')):
            jar.write(item, item.relative_to(classes).as_posix())
    run(jdk('java'), '-cp', tools / 'lib/d8.jar', 'com.android.tools.r8.D8', '--min-api', '23', '--lib', android, '--output', dex, classjar)
    unsigned = out / 'tun-probe-unsigned.apk'
    run(tools / ('aapt2' + exe), 'link', '-o', unsigned, '-I', android, '--manifest', source / 'AndroidManifest.xml')
    with zipfile.ZipFile(unsigned, 'a', zipfile.ZIP_DEFLATED) as apk:
        apk.write(dex / 'classes.dex', 'classes.dex')
    aligned = out / 'tun-probe-aligned.apk'
    run(tools / ('zipalign' + exe), '-f', '4', unsigned, aligned)
    key = out / 'probe-debug.p12'
    if not key.exists():
        run(jdk('keytool'), '-genkeypair', '-keystore', key, '-storetype', 'PKCS12', '-storepass', 'android', '-keypass', 'android', '-alias', 'probe', '-dname', 'CN=TUN Probe Test Only', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '3650', '-noprompt')
    apk = out / 'tun-probe.apk'
    signer = tools / 'lib/apksigner.jar'
    run(jdk('java'), '-jar', signer, 'sign', '--ks', key, '--ks-pass', 'pass:android', '--key-pass', 'pass:android', '--ks-key-alias', 'probe', '--out', apk, aligned)
    run(jdk('java'), '-jar', signer, 'verify', '--verbose', '--print-certs', apk)
    run(tools / ('aapt2' + exe), 'dump', 'badging', apk)
    print('APK:', apk)
    print('Install explicitly: adb install -r "' + str(apk) + '"')
    print('Run explicitly: adb shell am instrument -w -r -e port 18777 -e timeoutMs 5000 com.mica.tunprobe/.ProbeInstrumentation')


if __name__ == '__main__':
    main()
