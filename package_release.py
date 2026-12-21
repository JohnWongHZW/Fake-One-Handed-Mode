"""Prepare clean release APK output (APK only; no source zip or checksum manifest)."""
from pathlib import Path

ROOT = Path(__file__).resolve().parent
DIST = ROOT / 'dist'
VERSION = '1.2.6'
apk = DIST / f'OneHandedMode-{VERSION}.apk'
assert apk.is_file(), 'Run build.py first'

# Remove transient/legacy auxiliary files so dist/ stays APK + release notes only.
for stale in [
    DIST / f'OneHandedMode-{VERSION}.apk.idsig',
    DIST / f'OneHandedMode-{VERSION}-source.zip',
    DIST / f'OneHandedMode-{VERSION}-SHA256SUMS.txt',
]:
    if stale.exists():
        stale.unlink()

print('Release packaged cleanly:')
print(f'  {apk.name} ({apk.stat().st_size} bytes)')
