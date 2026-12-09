package app.freeraven.shell;

import android.os.Bundle;

// Runs in Shizuku's user-service process as the shell user (uid 2000).
interface IShellService {
    // Reserved by Shizuku: the server calls it to stop the service.
    void destroy() = 16777114;

    // Runs argv directly (no shell unless argv[0] is sh). Bundle keys: "code" (int, -1 = timed out), "out", "err".
    Bundle exec(in String[] argv, long timeoutMs) = 1;
}
