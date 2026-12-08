"""Runtime download: the 32/64-bit ABI decision, the upstream archive layout and the LWJGL 2 install.

The launcher downloads two things when a device needs them:

* a Java runtime, from ``MojoLauncher/android-openjdk-build-multiarch`` (``jre<n>-pojav.zip``);
* the Android port of LWJGL 2, from ``MojoLauncher/lwjgl2-glfw``.

Both have to be selected for the *process* ABI, not for the phone's CPU: a 32-bit APK on a 64-bit phone
can only run 32-bit libraries. These tests pin that mapping, the layouts the installers accept, and the
guards that keep a partial or foreign install from being used. They cannot download or start anything.

The upstream ``jre8-pojav.zip`` is flat - ``zip -j -r`` in ``.github/workflows/build.yml`` - and holds
``universal.tar.xz``, ``bin-<arch>.tar.xz``, ``version`` and ``lib/<arch>/`` for every CPU at once. The
per-ABI archives inside it are where the JVM binaries live, so an installer that only looks for
``<abi>/`` directories installs nothing.
"""
import io
import json
import shutil
import subprocess
import tarfile
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / 'ZalithLauncher/src/main/java'
ABIS = {
    'arm64-v8a': {'token': 'arm64', 'bits': 64, 'release': 'aarch64'},
    'armeabi-v7a': {'token': 'arm', 'bits': 32, 'release': 'aarch32'},
    'x86': {'token': 'x86', 'bits': 32, 'release': 'i386'},
    'x86_64': {'token': 'x86_64', 'bits': 64, 'release': 'amd64'},
}


def read(relative):
    return (SRC / relative).read_text()


def jre_pojav_zip(abi, *, arch_dir_layout=False, with_archives=True):
    """A ``jre8-pojav.zip`` shaped like the upstream one (flat), or a per-ABI tree variant."""
    buffer = io.BytesIO()
    universal = io.BytesIO()
    with tarfile.open(fileobj=universal, mode='w:xz') as tar:
        add(tar, 'lib/libzip.so', b'\x7fELF universal')
        add(tar, 'lib/modules', b'modules')
    bins = io.BytesIO()
    with tarfile.open(fileobj=bins, mode='w:xz') as tar:
        add(tar, 'release', b'JAVA_VERSION="1.8.0_442"\nOS_ARCH="%s"\n' % ABIS[abi]['release'].encode())
        add(tar, 'bin/java', b'\x7fELF java')
        add(tar, 'lib/%s/server/libjvm.so' % ABIS[abi]['release'], b'\x7fELF jvm')
    prefix = f'{abi}/' if arch_dir_layout else ''
    with zipfile.ZipFile(buffer, 'w', zipfile.ZIP_STORED) as archive:
        if with_archives:
            archive.writestr(prefix + 'universal.tar.xz', universal.getvalue())
            archive.writestr(prefix + f"bin-{ABIS[abi]['token']}.tar.xz", bins.getvalue())
        archive.writestr(prefix + 'version', b'deadbeef')
        archive.writestr(prefix + 'lib/libjawt.so', b'\x7fELF jawt')
        archive.writestr(prefix + f"lib/{ABIS[abi]['release']}/libjawt.so", b'\x7fELF jawt arch')
    return buffer.getvalue()


def add(tar, name, data):
    info = tarfile.TarInfo(name)
    info.size = len(data)
    tar.addfile(info, io.BytesIO(data))


def lwjgl_native_jar(entries):
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, 'w') as archive:
        for name, data in entries.items():
            archive.writestr(name, data)
    return buffer.getvalue()


class RuntimeAbiPythonMirrorTest(unittest.TestCase):
    """The Java mapping (RuntimeAbi) must agree with what the archives are called."""

    def test_abi_names_tokens_and_bits(self):
        source = read('com/movtery/zalithlauncher/utils/runtime/RuntimeAbi.java')
        for abi, info in ABIS.items():
            self.assertIn(f'case "{abi}":', source)
            self.assertIn(f'"{abi}":', source)
            self.assertIn(f'return "{info["token"]}"', source)
        # The bitness check is what the settings screen and the download dialog show.
        self.assertIn('return processArch == ARM64 || processArch == X86_64;', source)
        # Java 25 has no 32-bit x86 build (the bundled components skip that combination too).
        self.assertIn('if (processArch == X86 && javaVersion >= 25) return false;', source)

    def test_release_arch_names_match_the_upstream_archives(self):
        source = read('com/movtery/zalithlauncher/utils/runtime/RuntimeAbi.java')
        for info in ABIS.values():
            self.assertIn(f'"{info["release"]}"', source)

    def test_runtime_archive_name_records_the_abi(self):
        source = read('com/movtery/zalithlauncher/utils/runtime/RuntimeDownloadPlan.java')
        self.assertIn('return "Orbit-" + javaVersion + (arch == null ? "" : "-" + arch);', source)
        # A downloaded runtime must not overwrite a bundled one (Internal-17, ...).
        self.assertNotIn('"Internal-"', source)


class UpstreamArchiveLayoutTest(unittest.TestCase):
    """The installers must accept the archives the two upstream projects actually publish."""

    def test_jre_zip_is_flat_and_unpacked_by_nested_archives(self):
        installer = read('com/movtery/zalithlauncher/feature/download/RuntimeInstaller.java')
        # The upstream zip has no per-ABI directory: the flat layout is the one that must work.
        self.assertIn('bin-" + abiToken + ".tar.xz', installer)
        self.assertIn('"universal.tar.xz"', installer)
        # Both layouts are accepted, so a repacked (per-ABI tree) archive still installs.
        self.assertIn('stripAbiDirectory', installer)
        self.assertIn('isAbiName', read('com/movtery/zalithlauncher/utils/runtime/RuntimeAbi.java'))

    def zip_roundtrip(self, abi, **kwargs):
        data = jre_pojav_zip(abi, **kwargs)
        archive = zipfile.ZipFile(io.BytesIO(data))
        names = archive.namelist()
        token = ABIS[abi]['token']
        self.assertIn(f'bin-{token}.tar.xz', names)
        self.assertIn('universal.tar.xz', names)
        return archive

    def test_flat_zip_selects_this_abis_archive(self):
        for abi in ABIS:
            archive = self.zip_roundtrip(abi)
            # Every other ABI's archive would be a wrong-bitness JVM if it were unpacked.
            for other, info in ABIS.items():
                if other == abi:
                    continue
                self.assertNotIn(f'bin-{info["token"]}.tar.xz', archive.namelist())

    def test_release_file_gives_the_abi_multi_rt_uses(self):
        # MultiRTUtils.read takes OS_ARCH out of the archive's release file and RuntimeSelection
        # compares it with the process architecture: the two names have to be the same language.
        archive = zipfile.ZipFile(io.BytesIO(jre_pojav_zip('arm64-v8a')))
        bins = tarfile.open(fileobj=io.BytesIO(archive.read('bin-arm64.tar.xz')), mode='r:xz')
        release = bins.extractfile('release').read().decode()
        self.assertIn('OS_ARCH="aarch64"', release)

    def test_runtime_requires_a_jvm_library(self):
        installer = read('com/movtery/zalithlauncher/feature/download/RuntimeInstaller.java')
        # jre8-pojav keeps the JVM in lib/<arch>/server, not lib/server.
        self.assertIn('libjvm.so', installer)
        self.assertIn('findJvmLibrary', installer)

    def test_lwjgl2_support_libraries_come_from_the_apk(self):
        # The release jar has no libglfw.so/libjawt.so (checked against its asset list): they are
        # fetched from the upstream tree at a pinned commit and packaged into jniLibs.
        fetch = (ROOT / 'tools/fetch_lwjgl2_natives.py').read_text()
        self.assertIn('platform_build/glfw-android', fetch)
        self.assertIn("'libglfw.so', 'libjawt.so'", fetch)
        lock = json.loads((ROOT / 'tools/renderer-lock.json').read_text())
        self.assertRegex(lock['lwjgl2NativesCommit'], r'^[0-9a-f]{40}$')
        for abi in ABIS:
            for name in ('libglfw.so', 'libjawt.so'):
                self.assertRegex(lock['lwjgl2Natives'][f'{abi}/{name}'], r'^[0-9a-f]{64}$')
        # The digests are written next to the files and checked when they are copied.
        self.assertIn("{name}.sha256", fetch)
        # ...and the installer verifies them, then puts them next to the downloaded liblwjgl.so.
        installer = read('com/movtery/zalithlauncher/feature/download/RuntimeInstaller.java')
        self.assertIn('copyPackagedNatives(support, natives);', installer)
        self.assertIn('VerifiedDownload.sha256(target)', installer)
        manager = read('com/movtery/zalithlauncher/feature/download/RuntimeManager.kt')
        self.assertIn('ContextExecutor.getApplication().assets', manager)
        # jniLibs is not used: a subdirectory there is not packaged as native libraries.
        self.assertIn('assets/lwjgl2', fetch)

    def test_lwjgl2_natives_are_flat_in_their_jar(self):
        installer = read('com/movtery/zalithlauncher/feature/download/RuntimeInstaller.java')
        # The upstream build zips liblwjgl.so/liblwjgl64.so at the jar root:
        #   zip ../libs/lwjgl-native-$1.jar liblwjgl.so liblwjgl64.so
        flat = lwjgl_native_jar({'liblwjgl.so': b'\x7fELF lwjgl', 'liblwjgl64.so': b'\x7fELF lwjgl64'})
        names = zipfile.ZipFile(io.BytesIO(flat)).namelist()
        self.assertEqual(names, ['liblwjgl.so', 'liblwjgl64.so'])
        # The extractor must not require an <abi>/ prefix, and must still accept one.
        self.assertIn('name.contains("/") ? name.substring(name.lastIndexOf(\'/\') + 1) : name', installer)
        self.assertIn('boolean prefixed = name.contains("/");', installer)


class RuntimePolicyJvmTest(unittest.TestCase):
    """tests/java/RuntimeDownloadTest.java, compiled and run on a plain JVM.

    The selection logic has no Android imports on purpose, so the 32/64-bit rules can be asserted
    here instead of on a phone.
    """

    @unittest.skipUnless(shutil.which('javac') and shutil.which('java'),
                         'JDK required; executed by CompatibilityChecks CI')
    def test_policy_classes(self):
        sources = [str(p) for p in (SRC / 'com/movtery/zalithlauncher/utils/runtime').glob('*.java')]
        sources.append(str(SRC / 'com/movtery/zalithlauncher/launch/LwjglSelection.java'))
        sources.append(str(ROOT / 'tests/java/RuntimeDownloadTest.java'))
        with tempfile.TemporaryDirectory() as output:
            subprocess.run(['javac', '-d', output] + sources, check=True)
            subprocess.run(['java', '-ea', '-cp', output, 'RuntimeDownloadTest'], check=True)


class Lwjgl2InstallGuardTest(unittest.TestCase):
    """A partial LWJGL 2 install must never reach the game classpath."""

    def test_classpath_requires_every_jar_and_the_bridge(self):
        tools = read('net/kdt/pojavlaunch/Tools.java')
        self.assertIn('File bridge = new File(directory', tools)
        self.assertIn('LWJGL2_BRIDGE_JAR', tools)
        self.assertIn('if (!bridge.isFile()) return null;', tools)
        # Both link names are accepted: aarch64 loads liblwjgl.so, amd64 liblwjgl64.so.
        installer = read('com/movtery/zalithlauncher/feature/download/RuntimeInstaller.java')
        self.assertIn('new File(natives, "liblwjgl.so").isFile() || new File(natives, "liblwjgl64.so").isFile()', installer)

    def test_launch_only_uses_lwjgl2_when_it_is_installed(self):
        args = read('com/movtery/zalithlauncher/launch/LaunchArgs.kt')
        self.assertIn(') == LwjglSelection.Api.LWJGL2 && Tools.getLwjgl2ClassPath() != null', args)
        # The natives directory and the ABI name its loader expects are passed to the game JVM.
        self.assertIn('-Dorg.lwjgl.librarypath=', args)
        self.assertIn('lwjgl2ArchProperty', args)

    def test_lwjgl2_download_never_blocks_a_launch(self):
        game = read('com/movtery/zalithlauncher/launch/LaunchGame.kt')
        start = game.index('private fun ensureLwjgl2(')
        block = game[start:game.index('private fun showLaunchError', start)]
        # Every failure path returns true (continue): LWJGL 3 with lwjglx is still a working fallback.
        self.assertNotIn('return false', block)
        self.assertIn('this launch keeps the LWJGL 3 compatibility layer', block)

    def test_java_runtime_download_is_blocking_and_verified(self):
        manager = read('com/movtery/zalithlauncher/feature/download/RuntimeManager.kt')
        # One download path, always through the verifier (size + SHA-256 from the release API).
        self.assertEqual(manager.count('VerifiedDownload.download('), 2)
        self.assertIn('asset.sha256, asset.size, MAX_RUNTIME_BYTES', manager)
        # ...and the verifier is the only thing that writes the archive (partial files are .part).
        verify = read('com/movtery/zalithlauncher/feature/download/VerifiedDownload.java')
        self.assertIn('part.delete()', verify)
        self.assertIn('sha256', verify)
        # The archive is resolved out of the release manifest, not guessed from a URL.
        self.assertIn('RuntimeDownloadPlan.asset(', manager)
        self.assertIn('RuntimeDownloadPlan.UPSTREAM_MANIFEST', manager)

    def test_install_is_atomic(self):
        installer = read('com/movtery/zalithlauncher/feature/download/RuntimeInstaller.java')
        self.assertIn('.install', installer)
        self.assertIn('if (!staging.renameTo(destination))', installer)
        self.assertIn('requireRuntime(staging);', installer)


if __name__ == '__main__':
    unittest.main()
