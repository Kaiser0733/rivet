/* SPDX-License-Identifier: Apache-2.0
 * Android's passwd entry does not point into Rivet's shell HOME. Keep the
 * actual uid/name and give OpenSSH its ordinary per-project ~/.ssh paths.
 */
#include <pwd.h>
#include <stdlib.h>

struct passwd *__real_getpwuid(uid_t uid);

struct passwd *__wrap_getpwuid(uid_t uid) {
    struct passwd *original = __real_getpwuid(uid);
    if (original == NULL) return NULL;
    const char *home = getenv("HOME");
    if (home != NULL && home[0] == '/') original->pw_dir = (char *)home;
    original->pw_shell = "/system/bin/sh";
    return original;
}
