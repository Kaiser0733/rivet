package com.kaiser.rivet.shizuku;

import com.kaiser.rivet.shizuku.IShizukuShellOutput;
import com.kaiser.rivet.shizuku.ShizukuShellResult;

interface IShizukuShellService {
    void destroy() = 16777114;

    ShizukuShellResult run(String command, String cwd, int timeoutMs, IShizukuShellOutput output) = 1;

    void cancel() = 2;
}
