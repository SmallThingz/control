#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

// Optional app-private diagnostic directory. Never inherited by the connector.
static int trace_dir = -1;
enum { TRACE_LIMIT = 16 * 1024 };

static void open_trace_directory(void) {
    const char *path = getenv("RC_TUNNEL_DIAGNOSTICS_DIR");
    if (!path) return;
    trace_dir = open(path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    unsetenv("RC_TUNNEL_DIAGNOSTICS_DIR");
    if (trace_dir < 0) return;
    struct stat st;
    if (fstat(trace_dir, &st) || st.st_uid != geteuid()) {
        close(trace_dir);
        trace_dir = -1;
    }
}

static int open_trace(void) {
    return openat(trace_dir, "launcher.log", O_WRONLY | O_CREAT | O_APPEND | O_NOFOLLOW |
                  O_NONBLOCK | O_CLOEXEC, 0600);
}

static void append_trace(const char *message) {
    if (trace_dir < 0 || flock(trace_dir, LOCK_EX | LOCK_NB)) return;
    int fd = open_trace();
    struct stat st;
    struct timespec now;
    char line[224];
    if (fd < 0 || fstat(fd, &st) || !S_ISREG(st.st_mode) ||
        st.st_uid != geteuid() || st.st_nlink != 1 || clock_gettime(CLOCK_REALTIME, &now)) goto done;
    int size = snprintf(line, sizeof(line), "time_ms=%lld %s\n",
                        (long long)now.tv_sec * 1000 + now.tv_nsec / 1000000, message);
    if (size <= 0 || (size_t)size >= sizeof(line)) goto done;
    if (st.st_size > TRACE_LIMIT - size) {
        if (renameat(trace_dir, "launcher.log", trace_dir, "launcher.previous.log")) goto done;
        close(fd);
        fd = open_trace();
    }
    if (fd >= 0) (void)write(fd, line, (size_t)size);
done:
    if (fd >= 0) close(fd);
    flock(trace_dir, LOCK_UN);
}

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
    char message[160];
    int size = snprintf(message, sizeof(message),
        "stage=%s role=%s child_pid=%ld parent_pid=%ld errno=%d",
        stage, kind, (long)getpid(), (long)getppid(), error);
    if (size <= 0 || (size_t)size >= sizeof(message)) return;
    __android_log_print(error ? ANDROID_LOG_WARN : ANDROID_LOG_INFO, "PhoneTunnel", "%s", message);
    append_trace(message);
}

int main(int argc, char **argv) {
    if (argc < 3) return 2;
    open_trace_directory();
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
