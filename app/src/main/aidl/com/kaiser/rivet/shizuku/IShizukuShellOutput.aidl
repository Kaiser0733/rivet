package com.kaiser.rivet.shizuku;

interface IShizukuShellOutput {
    void onOutput(boolean stderr, in byte[] chunk);
}
