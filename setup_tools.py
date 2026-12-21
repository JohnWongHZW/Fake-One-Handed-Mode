"""Download official Android SDK Platform 36, Build Tools 36, and libxposed API/Service 102."""
from pathlib import Path
import concurrent.futures
import hashlib
import os
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parent / 'tools'
ROOT.mkdir(exist_ok=True)

JOBS = [
    (
        'https://dl.google.com/android/repository/platform-36_r02.zip',
        'platform.zip',
        '2c1a80dd4d9f7d0e6dd336ec603d9b5c55a6f576',
        'sha1',
        'platform',
        None,
    ),
    (
        'https://dl.google.com/android/repository/build-tools_r36_windows.zip',
        'build-tools.zip',
        'f16ccffd34de8790dede813a6c7d8e2c11a27b50',
        'sha1',
        'build-tools',
        None,
    ),
    (
        'https://repo.maven.apache.org/maven2/io/github/libxposed/api/102.0.0/api-102.0.0.aar',
        'libxposed-api-102.0.0.aar',
        '423484a6e1807e7a423c4b88fcd8176d104318259d91791877fed88fe91479d0',
        'sha256',
        None,
        'libxposed-api-102.jar',
    ),
    (
        'https://repo.maven.apache.org/maven2/io/github/libxposed/service/102.0.0/service-102.0.0.aar',
        'libxposed-service-102.0.0.aar',
        None,
        None,
        None,
        'libxposed-service-102.jar',
    ),
]


def fetch(job):
    url, name, digest, algo, dest, extract_jar = job
    path = ROOT / name
    if not path.exists():
        print(f'Downloading {name}...', flush=True)
        urllib.request.urlretrieve(url, path)
    if digest and algo:
        actual = hashlib.new(algo, path.read_bytes()).hexdigest()
        if actual != digest:
            raise RuntimeError(f'Checksum mismatch for {name}: {actual}')
    if extract_jar:
        with zipfile.ZipFile(path) as z:
            (ROOT / extract_jar).write_bytes(z.read('classes.jar'))
    if dest:
        target = ROOT / dest
        if not target.exists() or not any(target.iterdir()):
            with zipfile.ZipFile(path) as z:
                for entry in z.namelist():
                    if not (target / entry).resolve().is_relative_to(target.resolve()):
                        raise RuntimeError('Unsafe archive path: ' + entry)
                z.extractall(target)
    print(f'{name} ready', flush=True)


if __name__ == '__main__':
    if os.name != 'nt':
        raise SystemExit('Install Android SDK Platform 36+ and Build Tools 36+, set ANDROID_HOME, and place libxposed jars in tools/.')
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        list(pool.map(fetch, JOBS))
