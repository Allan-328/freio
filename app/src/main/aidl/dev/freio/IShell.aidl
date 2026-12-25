package dev.freio;

interface IShell {
    // Código reservado pelo Shizuku para encerrar o UserService
    void destroy() = 16777114;

    boolean forceStop(String pkg, int userId) = 1;
    boolean standby(String pkg, int userId) = 2;
    String processes() = 3;
    String foreground() = 4;
}
