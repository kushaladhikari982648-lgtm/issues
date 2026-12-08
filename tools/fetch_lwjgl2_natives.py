#!/usr/bin/env python3
"""Fetch the LWJGL 2 natives that its upstream release does not ship.

``MojoLauncher/lwjgl2-glfw`` builds ``liblwjgl.so`` (and ``liblwjgl64.so``) per ABI and publishes
them as ``lwjgl-native-<abi>.jar``; the ``libglfw.so`` and ``libjawt.so`` those libraries link
against live in the repository's ``platform_build/glfw-android/<abi>/`` tree and are *not* release
assets. Without them ``liblwjgl.so`` cannot be dlopen'ed at all:

    cannot locate symbol "glfwCreateWindow" referenced by "liblwjgl.so"

So the launcher cannot install a working LWJGL 2 from the release alone. This script (run by CI,
which has network access to github.com) fetches those four pairs and installs them into the APK's
``assets/lwjgl2/``, so they can be verified before use and copied next to the downloaded natives
on install (``<gameHome>/lwjgl2/natives``).

They are fetched instead of committed because they are third-party binaries: the source of truth is
the upstream repository, and the download is pinned to the commit that is recorded in
``tools/renderer-lock.json`` (``lwjgl2NativesCommit``), so a build is reproducible and a changed
upstream needs a reviewable lock update.

Usage:
    python3 tools/fetch_lwjgl2_natives.py --check     # verify the lock and skip when nothing is fetched
    python3 tools/fetch_lwjgl2_natives.py             # fetch and install into jniLibs
"""
import argparse
import hashlib
import json
import pathlib
import sys
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
LOCK = ROOT / 'tools/renderer-lock.json'
ASSETS = ROOT / 'ZalithLauncher/src/main/assets/lwjgl2'
REPOSITORY = 'MojoLauncher/lwjgl2-glfw'
ABIS = ('arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64')
FILES = ('libglfw.so', 'libjawt.so')


def raw_url(commit, abi, name):
    return f'https://raw.githubusercontent.com/{REPOSITORY}/{commit}/platform_build/glfw-android/{abi}/{name}'


def download(url):
    request = urllib.request.Request(url, headers={'User-Agent': 'OrbitLauncher-build'})
    with urllib.request.urlopen(request, timeout=120) as response:
        data = response.read()
    if data[:4] != b'\x7fELF':
        raise SystemExit(f'{url} did not return an ELF library')
    return data


def expected(commit):
    return json.loads(LOCK.read_text())['lwjgl2Natives']


def check(commit):
    """Verify that every file is installed and matches its recorded size and digest."""
    recorded = expected(commit)
    problems = []
    for abi in ABIS:
        for name in FILES:
            digest = recorded.get(f'{abi}/{name}')
            target = ASSETS / abi / name
            stamp = ASSETS / abi / f'{name}.sha256'
            if digest is None:
                problems.append(f'no digest recorded for {abi}/{name}')
            elif not target.is_file():
                problems.append(f'missing {target.relative_to(ROOT)}')
            elif hashlib.sha256(target.read_bytes()).hexdigest() != digest:
                problems.append(f'{target.relative_to(ROOT)} does not match the lock')
            elif not stamp.is_file() or stamp.read_text().strip() != digest:
                problems.append(f'{stamp.relative_to(ROOT)} is missing or stale')
    return problems


def fetch(commit):
    recorded = expected(commit)
    updated = {}
    for abi in ABIS:
        destination = ASSETS / abi
        destination.mkdir(parents=True, exist_ok=True)
        for name in FILES:
            data = download(raw_url(commit, abi, name))
            (destination / name).write_bytes(data)
            digest = hashlib.sha256(data).hexdigest()
            # Read at install time by RuntimeInstaller.unpackPackagedNatives.
            (destination / f'{name}.sha256').write_text(digest + '\n')
            recorded_digest = recorded.get(f'{abi}/{name}')
            if recorded_digest is not None and recorded_digest != digest:
                raise SystemExit(f'{abi}/{name} changed upstream at the pinned commit ({digest})')
            updated[f'{abi}/{name}'] = digest
            print(f'{abi}/{name}: {len(data)} bytes {digest[:12]}')
    if updated != {key: value for key, value in recorded.items() if key in updated}:
        lock = json.loads(LOCK.read_text())
        lock['lwjgl2Natives'] = updated
        LOCK.write_text(json.dumps(lock, indent=2) + '\n')
        print(f'updated {LOCK.relative_to(ROOT)}')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--check', action='store_true', help='only verify, do not download')
    args = parser.parse_args()
    commit = json.loads(LOCK.read_text())['lwjgl2NativesCommit']
    if args.check:
        problems = check(commit)
        for problem in problems:
            print(f'ERROR: {problem}', file=sys.stderr)
        return 1 if problems else 0
    fetch(commit)
    problems = check(commit)
    for problem in problems:
        print(f'ERROR: {problem}', file=sys.stderr)
    return 1 if problems else 0


if __name__ == '__main__':
    sys.exit(main())
