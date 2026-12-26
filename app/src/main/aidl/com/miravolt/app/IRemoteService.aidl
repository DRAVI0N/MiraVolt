package com.miravolt.app;

// Read-only shell bridge run through Shizuku's UserService (shell uid).
// Only fixed dumpsys commands are ever sent from the app side.
interface IRemoteService {
    String exec(String command) = 1;
    void destroy() = 16777114;
}
