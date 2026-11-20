#include <signal.h>
#include <stdlib.h>
#include <sys/prctl.h>
#include <unistd.h>

int main(int argc, char **argv) {
    if (argc < 3) return 2;
    char *end;
    long parent = strtol(argv[1], &end, 10);
    if (*end || parent <= 1 || getppid() != parent) return 2;
    if (prctl(PR_SET_PDEATHSIG, SIGKILL) == -1 || getppid() != parent) return 2;
    execv(argv[2], argv + 2);
    return 126;
}
