package com.kaiser.rivet.shizuku;

interface IShizukuShellService {
    void destroy() = 16777114;

    ShizukuShellResult run(String command, String cwd, int timeoutMs, IShizukuShellOutput output);

    void cancel();
}
