package com.hyperlaunch.app;

interface IShellService {
    void destroy() = 16777114;
    String runCommand(String command) = 1;
    String readFile(String path) = 2;
    int getUid() = 3;
    String runCommandWithTimeout(String command, int timeoutSec) = 4;
}
