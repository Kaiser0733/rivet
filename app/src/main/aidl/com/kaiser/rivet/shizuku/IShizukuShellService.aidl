package com.kaiser.rivet.shizuku;

import com.kaiser.rivet.shizuku.IShizukuShellOutput;
import com.kaiser.rivet.shizuku.ShizukuShellResult;

interface IShizukuShellService {
    void destroy() = 16777114;

    ShizukuShellResult run(String command, String cwd, int timeoutMs, IShizukuShellOutput output) = 1;

    void cancel() = 2;

    String fileList(String path) = 3;

    String fileStat(String path) = 4;

    String fileRead(String path, long offset, int maxBytes) = 5;

    String fileWrite(String path, long offset, in byte[] data, boolean append) = 6;

    String fileMkdir(String path, boolean parents) = 7;

    String fileCopy(String source, String target, boolean recursive, boolean overwrite) = 8;

    String fileMove(String source, String target, boolean overwrite) = 9;

    String fileDelete(String path, boolean recursive) = 10;
}
