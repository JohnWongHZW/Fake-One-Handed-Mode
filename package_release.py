"""Package release APK, clean source archive, and SHA-256 checksums."""
from pathlib import Path
import hashlib
import zipfile

ROOT = Path(__file__).resolve().parent
DIST = ROOT / 'dist'
VERSION = '1.2.5'
apk = DIST / f'OneHandedMode-{VERSION}.apk'
assert apk.is_file(), 'Run build.py first'

top_files = [
    'build.py', 'setup_tools.py', 'package_release.py',
    'README.md', 'README_EN.md', 'BUILDING.md', 'LICENSE', 'NOTICE',
]
inputs = [ROOT / n for n in top_files if (ROOT / n).is_file()]
for folder in ['src', 'app', 'tests']:
    if (ROOT / folder).is_dir():
        inputs.extend(p for p in (ROOT / folder).rglob('*') if p.is_file() and '__pycache__' not in p.parts)

assert all(p.suffix not in ('.p12', '.keystore', '.idsig') and 'password' not in p.name.lower() for p in inputs)

source_zip = DIST / f'OneHandedMode-{VERSION}-source.zip'
with zipfile.ZipFile(source_zip, 'w', zipfile.ZIP_DEFLATED) as z:
    z.writestr('app/assets/', '')
    for p in sorted(inputs):
        z.write(p, p.relative_to(ROOT).as_posix())
with zipfile.ZipFile(source_zip) as z:
    assert z.testzip() is None

files = [apk, source_zip]
idsig = DIST / f'OneHandedMode-{VERSION}.apk.idsig'
if idsig.exists():
    idsig.unlink()
checksums = ''.join(f'{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.name}\n' for p in files)
(DIST / f'OneHandedMode-{VERSION}-SHA256SUMS.txt').write_text(checksums, encoding='utf-8')
print('Release packaged cleanly:')
for p in files:
    print(f'  {p.name} ({p.stat().st_size} bytes)')
