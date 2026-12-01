#include <android/log.h>
#include <errno.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <unistd.h>

static const char *role(int argc, char **argv) {
    const char *slash = strrchr(argv[2], '/');
    const char *binary = slash ? slash + 1 : argv[2];
    if (strcmp(binary, "librc_openai_tunnel.so") == 0) return "chatgpt";
    if (strcmp(binary, "librc_cloudflared.so") == 0)
        return strcmp(argv[argc - 1], "login") == 0 ? "cloudflare_login" : "cloudflare";
    return "other";
}

// execv preserves this PID. Arguments, environment and paths can contain credentials.
static void event(const char *stage, const char *kind, int error) {
    __android_log_print(error ? ANDROID_LOG_WARN : ANDROID_LOG_INFO, "PhoneTunnel",
        "stage=%s role=%s child_pid=%ld parent_pid=%ld errno=%d",
        stage, kind, (long)getpid(), (long)getppid(), error);
}

int main(int argc, char **argv) {
    if (argc < 3) return 2;
    const char *kind = role(argc, argv);
    char *end;
    long parent = strtol(argv[1], &end, 10);
    if (*end || parent <= 1 || getppid() != parent) {
        event("launcher_parent_mismatch", kind, 0);
        return 2;
    }
    if (prctl(PR_SET_PDEATHSIG, SIGKILL) == -1) {
        event("launcher_parent_guard_failed", kind, errno);
        return 2;
    }
    if (getppid() != parent) {
        event("launcher_parent_changed", kind, 0);
        return 2;
    }
    event("launcher_exec_attempt", kind, 0);
    execv(argv[2], argv + 2);
    event("launcher_exec_failed", kind, errno);
    return 126;
}
