"""Linux/JDK 17 smoke for production state channel, monitor and stdio lifetimes."""
from pathlib import Path
import shutil
import subprocess
import tempfile

jni = Path("terminal-emulator/src/main/jni").resolve()
with tempfile.TemporaryDirectory() as directory:
    root = Path(directory)
    source = root / "command.c"
    source.write_text((jni / "command.c").read_text().replace('"/system/bin/sh"', '"/bin/sh"'))
    javac = Path(shutil.which("javac")).resolve()
    include = javac.parent.parent / "include"
    library = root / "libcommand.so"
    subprocess.run([
        "cc", "-shared", "-fPIC", "-Wall", "-Wextra", "-Werror", "-I", str(include),
        "-I", str(include / "linux"), "-I", str(jni), str(source), "-o", str(library),
    ], check=True)
    java = root / "CommandNative.java"
    java.write_text(r"""
package com.kaiser.rivet.runtime;
import java.io.*;
import java.util.*;
public class CommandNative {
    native int[] start(String command, String cwd, String[] environment, long limit);
    native int[] startWithState(String command, String cwd, String[] environment, long limit);
    native int waitFor(int pid);
    native void closeFd(int fd);
    void check(int fd, String expected) throws Exception {
        try (FileInputStream in = new FileInputStream("/proc/self/fd/" + fd)) {
            if (!Arrays.equals(expected.getBytes("UTF-8"), new BufferedInputStream(in).readAllBytes()))
                throw new AssertionError("unexpected state/stdout/stderr");
        } finally { closeFd(fd); }
    }
    int fdCount() { return new File("/proc/self/fd").list().length; }
    void run(String cwd) throws Exception {
        String[] env = {"PATH=/usr/bin:/bin"};
        List<FileInputStream> held = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            // Force fd 9 to collide with different native pipe endpoints.
            int count = fdCount();
            int[] legacy = start("printf plain", cwd, env, 0);
            if (legacy.length != 3 || waitFor(legacy[0]) != 0) throw new AssertionError();
            check(legacy[1], "plain"); check(legacy[2], "");
            int[] child = startWithState(
                "printf stdout; printf stderr >&2; printf 'state\\0done\\0' >&9; exit 7", cwd, env, 0);
            if (child.length != 4 || waitFor(child[0]) != 7) throw new AssertionError();
            check(child[1], "stdout"); check(child[2], "stderr"); check(child[3], "state\0done\0");
            if (count != fdCount()) throw new AssertionError("descriptor leak");
            held.add(new FileInputStream("/dev/null"));
        }
        for (FileInputStream in : held) in.close();
        System.out.println("PASS: 12 legacy + 12 state-capturing commands, isolated NULs, exit code 7, no fd growth");
    }
    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        new CommandNative().run(args[1]);
    }
}
""")
    subprocess.run([str(javac), "-d", directory, str(java)], check=True)
    subprocess.run([str(javac.parent / "java"), "-cp", directory,
                    "com.kaiser.rivet.runtime.CommandNative", str(library), directory],
                   check=True, timeout=15)
