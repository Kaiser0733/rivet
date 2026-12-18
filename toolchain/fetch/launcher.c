// SPDX-License-Identifier: Apache-2.0
// Android refuses executable scripts on app-writable storage. Keep the launcher
// in nativeLibraryDir and use only the bundled interpreter and standard library.
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

int main(int argc, char **argv) {
    if (argc < 1) return 2;
    const char *name = strrchr(argv[0], '/');
    name = name ? name + 1 : argv[0];
    const int fetch = !strcmp(name, "wget") || !strcmp(name, "curl");
    const int shim = !strcmp(name, "xdg-open") || !strcmp(name, "termux-clipboard-set") ||
        !strcmp(name, "termux-clipboard-get") || !strcmp(name, "xclip") || !strcmp(name, "xsel");
    if (!fetch && !shim) return 2;

    char path[PATH_MAX];
    ssize_t n = readlink("/proc/self/exe", path, sizeof(path) - 1);
    if (n <= 0 || n >= (ssize_t)sizeof(path) - 1) return 127;
    path[n] = 0;
    char *slash = strrchr(path, '/');
    if (!slash || (size_t)(slash - path) + sizeof("/libpython3.so") > sizeof(path)) return 127;
    strcpy(slash, "/libpython3.so");

    // -I ignores PYTHONHOME, which Rivet needs to locate the extracted stdlib.
    unsetenv("PYTHONPATH");
    unsetenv("PYTHONINSPECT");
    unsetenv("PYTHONSTARTUP");
    char **args = calloc((size_t)argc + 5, sizeof(char *));
    if (!args) return 127;
    args[0] = path;
    args[1] = "-BPS";
    args[2] = "-m";
    args[3] = fetch ? "_rivet_fetch" : "_rivet_terminal";
    args[4] = (char *)name;
    for (int i = 1; i < argc; i++) args[i + 4] = argv[i];
    execv(path, args);
    fprintf(stderr, "%s: Rivet Python is unavailable.\n", name);
    return 127;
}
