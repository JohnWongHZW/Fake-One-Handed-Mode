"""Clean-build the standalone libxposed API 102 APK (Fake One-Handed Mode 1.2.6)."""
from pathlib import Path
import hashlib
import os
import secrets
import shutil
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parent
os.chdir(ROOT)

SDK = Path(os.environ.get('ANDROID_HOME', ROOT / 'tools'))
platforms = list(SDK.rglob('android.jar'))
build_tools = list(SDK.rglob('aapt2.exe')) + list(SDK.rglob('aapt2'))
if not platforms or not build_tools:
    raise SystemExit('Set ANDROID_HOME with platform 36+ & build-tools 36+, or run setup_tools.py first.')
ANDROID = sorted(platforms)[-1]
BT = build_tools[0].parent

JAVA_HOME = Path(os.environ.get('JAVA_HOME', r'D:\Java\17'))


def java_tool(name):
    p = JAVA_HOME / 'bin' / (name + ('.exe' if os.name == 'nt' else ''))
    return str(p) if p.exists() else name


def run(*args):
    argv = []
    for x in args:
        if isinstance(x, Path) and x.is_absolute() and x.is_relative_to(ROOT):
            x = x.relative_to(ROOT)
        argv.append(str(x))
    subprocess.run(argv, check=True)


VERSION = '1.2.6'
API_JAR = ROOT / 'tools/libxposed-api-102.jar'
SERVICE_JAR = ROOT / 'tools/libxposed-service-102.jar'
if not API_JAR.exists() or not SERVICE_JAR.exists():
    raise SystemExit('Missing libxposed jars in tools/. Run setup_tools.py first.')

BUILD = ROOT / 'build' / VERSION
if BUILD.exists():
    shutil.rmtree(BUILD)
for path in [BUILD / 'classes', BUILD / 'dex', BUILD / 'tests', ROOT / 'dist', ROOT / 'app/assets']:
    path.mkdir(parents=True, exist_ok=True)

sources = sorted((ROOT / 'src').rglob('*.java'))
classpath = os.pathsep.join([str(ANDROID), str(API_JAR), str(SERVICE_JAR)])
run(java_tool('javac'), '-encoding', 'UTF-8', '--release', '11', '-cp', classpath,
    '-d', BUILD / 'classes', *sources)

# Run host-side pure Java unit tests (Geometry, Reflect, ScaleMemory)
test_sources = sorted((ROOT / 'tests').rglob('*.java'))
if test_sources:
    run(java_tool('javac'), '-encoding', 'UTF-8', '--release', '11', '-d', BUILD / 'tests',
        ROOT / 'src/com/johnwong/onehandedmode/Protocol.java',
        ROOT / 'src/com/johnwong/onehandedmode/Geometry.java',
        ROOT / 'src/com/johnwong/onehandedmode/Reflect.java',
        ROOT / 'src/com/johnwong/onehandedmode/ScaleMemory.java',
        *test_sources)
    run(java_tool('java'), '-cp', BUILD / 'tests', 'com.johnwong.onehandedmode.UnitTests')

# Package compiled classes + libxposed-service classes into classes.jar for D8
with zipfile.ZipFile(BUILD / 'classes.jar', 'w', zipfile.ZIP_DEFLATED) as z:
    for p in (BUILD / 'classes').rglob('*.class'):
        z.write(p, p.relative_to(BUILD / 'classes').as_posix())
    with zipfile.ZipFile(SERVICE_JAR) as svc:
        for info in svc.infolist():
            if info.filename.endswith('.class'):
                z.writestr(info.filename, svc.read(info.filename))

run(java_tool('java'), '-cp', BT / 'lib/d8.jar', 'com.android.tools.r8.D8', '--min-api', '33',
    '--lib', ANDROID, '--classpath', API_JAR,
    '--output', BUILD / 'dex', BUILD / 'classes.jar')

suffix = '.exe' if os.name == 'nt' else ''
run(BT / ('aapt2' + suffix), 'compile', '--dir', ROOT / 'app/res', '-o', BUILD / 'resources.zip')
run(BT / ('aapt2' + suffix), 'link', '-o', BUILD / 'unsigned.apk', '--manifest', ROOT / 'app/AndroidManifest.xml',
    '-I', ANDROID, '-A', ROOT / 'app/assets', '--auto-add-overlay', BUILD / 'resources.zip')

with zipfile.ZipFile(BUILD / 'unsigned.apk', 'a', zipfile.ZIP_DEFLATED) as z:
    for dex in sorted((BUILD / 'dex').glob('classes*.dex')):
        z.write(dex, dex.name)
    for resource in (ROOT / 'app/java-resources').rglob('*'):
        if resource.is_file():
            z.write(resource, resource.relative_to(ROOT / 'app/java-resources').as_posix())

run(BT / ('zipalign' + suffix), '-f', '-p', '4', BUILD / 'unsigned.apk', BUILD / 'aligned.apk')

signing = ROOT / 'tools/local-signing'
signing.mkdir(exist_ok=True)
password = signing / 'password.txt'
key = signing / 'onehandedmode.p12'
if not key.exists():
    password.write_text(secrets.token_urlsafe(30), encoding='utf-8')
    run(java_tool('keytool'), '-genkeypair', '-keystore', key, '-storetype', 'PKCS12',
        '-storepass:file', password, '-alias', 'onehandedmode', '-keyalg', 'RSA', '-keysize', '3072',
        '-validity', '10000', '-dname', 'CN=Fake One-Handed Mode, O=LiulangBenzishangren, C=CN')

apk = ROOT / f'dist/OneHandedMode-{VERSION}.apk'
signer = BT / 'lib/apksigner.jar'
run(java_tool('java'), '-jar', signer, 'sign', '--ks', key, '--ks-pass', 'file:' + str(password),
    '--ks-key-alias', 'onehandedmode', '--out', apk, BUILD / 'aligned.apk')
run(java_tool('java'), '-jar', signer, 'verify', '--verbose', apk)
run(BT / ('zipalign' + suffix), '-c', '-p', '4', apk)

with zipfile.ZipFile(apk) as z:
    assert z.read('META-INF/xposed/java_init.list').decode().strip() == 'com.johnwong.onehandedmode.Entry'
    assert 'minApiVersion=102' in z.read('META-INF/xposed/module.prop').decode()
    scopes = [s.strip() for s in z.read('META-INF/xposed/scope.list').decode().splitlines() if s.strip()]
    assert 'system' in scopes and 'com.android.systemui' in scopes
    assert 'classes.dex' in z.namelist()

digest = hashlib.sha256(apk.read_bytes()).hexdigest()
print('Built:', apk)
print('SHA256:', digest)
