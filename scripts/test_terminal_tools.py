"""Checks-only terminal-toolchain contract, independent of the Android build."""
import importlib.util
import os
from pathlib import Path
import stat
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parent.parent
TOOLS = ROOT / "toolchain/terminal-tools"
NATIVE = ROOT / "toolchain/src/main/jniLibs/arm64-v8a"


def load(path):
    spec = importlib.util.spec_from_file_location(path.stem, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


verify = load(TOOLS / "verify.py")


class TerminalToolsTest(unittest.TestCase):
    def test_recipe_pins_and_verifier_cover_every_advertised_native_command(self):
        manifest = [line.split() for line in (TOOLS / "sources.tsv").read_text().splitlines()
                    if line and not line.startswith("#")]
        self.assertEqual(len(manifest), 8)
        for name, sha, url in manifest:
            with self.subTest(name=name):
                self.assertRegex(sha, r"^[0-9a-f]{64}$")
                self.assertTrue(url.startswith("https://"), url)
        recipe = (TOOLS / "build.sh").read_text()
        runtime = (ROOT / "app/src/main/java/com/kaiser/rivet/runtime/Toolchain.kt").read_text()
        for command, filename in verify.BINARIES.items():
            with self.subTest(command=command):
                self.assertIn(f'"{command}" to "{filename}"', runtime)
                self.assertIn(filename, recipe)
        for name in ("build.sh", "import-candidate.sh"):
            subprocess.run(["bash", "-n", str(TOOLS / name)], check=True)

    def test_jq_build_runs_generated_source_and_vendor_phases(self):
        recipe = (TOOLS / "build.sh").read_text()
        jq_build = recipe.split('    cd "$SRC/jq-1.8.2"\n', 1)[1].split("\n)\n", 1)[0]
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp)
            vendor = source / "vendor/oniguruma/src"
            vendor.mkdir(parents=True)
            (source / "src").mkdir()
            configure = source / "configure"
            configure.write_text("#!/bin/sh\nexit 0\n")
            configure.chmod(0o755)
            (vendor / "Makefile").write_text(
                "libonig.la:\n\tmkdir -p .libs && touch .libs/libonig.la\n"
            )
            (source / "Makefile").write_text(
                "all: src/builtin.inc\n"
                "\t$(MAKE) -C vendor/oniguruma/src libonig.la\n\t$(MAKE) jq\n"
                "src/builtin.inc:\n\ttouch $@\n"
                "jq: vendor/oniguruma/src/.libs/libonig.la\n"
                "\ttest -f src/builtin.inc && touch jq\n"
            )

            result = subprocess.run(
                ["bash", "-eu", "-c",
                 'ship() { test -f "$1"; }\nHOST=host BUILD=host JOBS=2\n' + jq_build],
                cwd=source, capture_output=True, text=True,
            )
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertTrue((source / "jq").exists())

    def _run_openssh_recipe(self, source, configure_body, *, expect_failure=False):
        recipe = (TOOLS / "build.sh").read_text()
        build = recipe.split('    cd "$SRC/openssh-10.6p2"\n', 1)[1].split("\n)\n", 1)[0]
        compat = source / "openbsd-compat"
        compat.mkdir()
        fixture = TOOLS.parent.parent / "scripts/fixtures/openssh-resolver.c"
        (compat / "getrrsetbyname.c").write_bytes(fixture.read_bytes())
        (compat / "explicit_bzero.c").write_text(
            "#include <string.h>\n"
            "/* volatile call prevents dead-store elimination\n */\n"
            "static void (* volatile ssh_bzero)(void *, size_t) = bzero;\n\n"
            "void explicit_bzero(void *p, size_t n) {\n"
            "\tif (n == 0) return;\n\n\tssh_bzero(p, n);\n}\n"
        )
        configure = source / "configure"
        configure.write_text("#!/bin/sh\n" + configure_body + "\n")
        configure.chmod(0o755)
        (source / "pathnames.h").write_text('#define _PATH_SSH_PROGRAM "/usr/bin/ssh"\n#define _PATH_CP "cp"\n')
        (source / "Makefile").write_text(
            "SSH_PROGRAM=/system/bin/ssh\n"
            "ssh scp ssh-keygen:\n\ttouch $@\n"
            "\tcase $@ in scp) printf '%s\\n' '$(SSH_PROGRAM)' > ssh-program;; esac\n"
        )
        result = subprocess.run(
            ["bash", "-eu", "-c",
             'ship() { test -f "$1"; }\n'
             'export CC=cc\nCFLAGS= LDFLAGS= WORK=. DEPS=. HOST=host BUILD=host JOBS=1\n'
             'here=$1\n' + build, "openssh-recipe", str(TOOLS)],
            cwd=source, capture_output=True, text=True,
        )
        if not expect_failure:
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        return result

    def test_openssh_retains_bionics_parameterized_sentinel_attribute(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp)
            (source / "probe.c").write_text(
                "#if !defined(HAVE_ATTRIBUTE__SENTINEL__) && !defined(__sentinel__)\n"
                "# define __sentinel__\n"
                "#endif\n"
                "int phone_execle(const char *path, const char *arg0, ...)\n"
                "    __attribute__((__sentinel__(1)));\n"
            )
            self._run_openssh_recipe(source, '"$CC" $CPPFLAGS -fsyntax-only probe.c')

    def test_scp_resolves_ssh_from_the_relocated_toolchain(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp)
            self._run_openssh_recipe(source, "exit 0")
            self.assertEqual((source / "ssh-program").read_text(), "ssh\n")

    def test_openssh_uses_bionics_header_bzero_instead_of_its_fallback(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp)
            include = source / "include"
            include.mkdir()
            (include / "strings.h").write_text(
                "#pragma once\n#include <stddef.h>\n"
                "#define bzero(b, len) __bionic_bzero((b), (len))\n"
                "static inline void __bionic_bzero(void *b, size_t len)"
                " { __builtin_memset(b, 0, len); }\n"
            )
            (source / "fallback.c").write_text(
                "#include <strings.h>\n#ifndef HAVE_BZERO\n"
                "void bzero(void *b, size_t n) { (void)__builtin_memset(b, 0, n); }\n"
                "#endif\n"
                "void clear(void *b, size_t n) { bzero(b, n); }\n"
            )
            self._run_openssh_recipe(
                source,
                'flag=\nfor arg; do\n'
                '  [ "$arg" != ac_cv_func_bzero=yes ] || flag=-DHAVE_BZERO=1\n'
                'done\n"$CC" $CPPFLAGS $flag -Werror=implicit-int -fsyntax-only fallback.c',
            )
            subprocess.run([str(source / "bzero-probe")], check=True)

    def test_openssh_checks_bzero_before_using_the_configure_hint(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp)
            include = source / "include"
            include.mkdir()
            (include / "strings.h").write_text("/* No bzero in this target. */\n")
            result = self._run_openssh_recipe(source, "touch configured", expect_failure=True)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("bzero", result.stderr)
            self.assertFalse((source / "configured").exists())

    def test_openssh_wipes_memory_when_bionic_bzero_has_no_address(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp)
            include = source / "include"
            include.mkdir()
            (include / "string.h").write_text(
                "#include <stddef.h>\nvoid *memset(void *, int, size_t);\n"
                "#define bzero(b, len) memset((b), 0, (len))\n"
            )
            (source / "wipe.c").write_text(
                "#include <stddef.h>\nvoid explicit_bzero(void *, size_t);\n"
                "int main(void) {\n"
                "    char data[] = {1, 2, 3};\n"
                "    explicit_bzero(NULL, 0);\n"
                "    explicit_bzero(data, sizeof(data));\n"
                "    return data[0] || data[1] || data[2];\n}\n"
            )
            self._run_openssh_recipe(
                source,
                '"$CC" $CPPFLAGS -D__ANDROID__=1 -O2 -Werror '
                'openbsd-compat/explicit_bzero.c wipe.c -o wipe',
            )
            subprocess.run([str(source / "wipe")], check=True)

    def test_bionic_sshfp_uses_public_queries_but_does_not_assert_dnssec(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp)
            self._run_openssh_recipe(
                source,
                'set -e\n'
                '"$CC" -D__ANDROID__=1 -Werror openbsd-compat/getrrsetbyname.c -o resolver\n'
                '"$CC" -Werror openbsd-compat/getrrsetbyname.c -o resolver-portable',
            )
            for name in ("resolver", "resolver-portable"):
                with self.subTest(name=name):
                    subprocess.run([str(source / name)], check=True)

    def test_libarchive_recipe_finds_android_large_file_header(self):
        recipe = (TOOLS / "build.sh").read_text()
        build = recipe.split('    cd "$SRC/libarchive-3.8.11"\n', 1)[1].split("\n)\n", 1)[0]
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp)
            headers = source / "contrib/android/include"
            headers.mkdir(parents=True)
            (headers / "android_lf.h").write_text("typedef long long archive_file_offset;\n")
            (source / "archive.h").write_text('#include "android_lf.h"\n')
            (source / "probe.c").write_text(
                '#include "archive.h"\n'
                '_Static_assert(sizeof(archive_file_offset) == 8, "missing wide offset");\n'
                '#if CALLER_CPPFLAGS != 1\n#error caller CPPFLAGS lost\n#endif\n'
            )
            configure = source / "configure"
            configure.write_text('#!/bin/sh\n"$CC" $CPPFLAGS -Werror -fsyntax-only probe.c\n')
            configure.chmod(0o755)
            (source / "Makefile").write_text("bsdtar bsdunzip:\n\ttouch $@\n")

            result = subprocess.run(
                ["bash", "-eu", "-c",
                 'ship() { test -f "$1"; }\n'
                 'export CC=cc CPPFLAGS=-DCALLER_CPPFLAGS=1\n'
                 'HOST=host BUILD=host JOBS=1\n' + build],
                cwd=source, capture_output=True, text=True,
            )
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_real_busybox_can_supply_the_already_shipped_gzip(self):
        size, compressed, digest = verify.inspect(NATIVE / "libbusybox.so")
        self.assertGreater(size, compressed)
        self.assertEqual(len(digest), 64)
        self.assertIn("CONFIG_GZIP=y", (ROOT / "toolchain/busybox.config").read_text())

    def test_source_only_is_not_packaged_and_partial_set_is_rejected(self):
        expected = set(verify.BINARIES.values())
        present = {path.name for path in NATIVE.iterdir()} & expected
        if not present:
            self.assertFalse((ROOT / "toolchain/src/main/assets/terminal-tool-notices").exists())
            return
        self.assertEqual(present, expected)
        notice = ROOT / "toolchain/src/main/assets/terminal-tool-notices"
        self.assertTrue((notice / "LICENSE-SHA256SUMS").is_file())
        self.assertTrue((notice / "SOURCES.tsv").is_file())
        for filename in sorted(present):
            with self.subTest(filename=filename):
                verify.inspect(NATIVE / filename)

    def test_missing_non_executable_fake_and_non_android_inputs_are_not_shippable(self):
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            with self.assertRaises(ValueError):
                verify.inspect(d / "librivet_gh.so")
            shim = d / "shim"
            shim.write_text("not ELF")
            with self.assertRaises(ValueError):
                verify.inspect(shim)
            shim.chmod(stat.S_IRUSR | stat.S_IXUSR)
            with self.assertRaises(subprocess.CalledProcessError):
                verify.inspect(shim)
            ls = Path("/bin/ls")
            if ls.exists() and os.access(ls, os.X_OK):
                with self.assertRaises(ValueError):
                    verify.inspect(ls)


if __name__ == "__main__":
    unittest.main()
