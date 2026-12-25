package dev.freio;

interface IShell {
    // Código reservado pelo Shizuku para encerrar o UserService
    void destroy() = 16777114;

    void configure(String json) = 1;
    String snapshot() = 2;
    String run(in String[] cmd) = 3;
    String log() = 4;
    int brake() = 5;
}
