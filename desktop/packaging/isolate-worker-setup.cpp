// One-time native Control worker drop-in editor. Does not restart Control.
#include <cerrno>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <iostream>
#include <stdexcept>
#include <string>
#include <string_view>
#include <vector>
#include <fcntl.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <unistd.h>
#ifndef CONTROL_WORKER_SETUP_TEST
#include <spawn.h>
#include <sys/wait.h>
extern char** environ;
#endif
namespace fs = std::filesystem;
constexpr std::string_view setup = "ExecStartPre=%h/.local/bin/dc-container --setup-only";
constexpr std::string_view scoped = "ExecStartPre=/usr/bin/systemd-run --user --scope --collect --quiet --description=Control-container-setup -- %h/.local/bin/dc-container --setup-only";
[[noreturn]] void fail(std::string_view operation) {
    int code = errno;
    throw std::runtime_error(std::string(operation) + ": " + std::strerror(code));
}
struct Fd {
    int value;
    explicit Fd(int fd) : value(fd) { if (fd < 0) fail("open"); }
    Fd(const Fd&) = delete;
    Fd& operator=(const Fd&) = delete;
    ~Fd() { close(value); }
};
bool same(const struct stat& a, const struct stat& b) {
    return a.st_dev == b.st_dev && a.st_ino == b.st_ino;
}
void owned(const struct stat& value) {
    if (!S_ISREG(value.st_mode) || value.st_uid != getuid()) {
        throw std::runtime_error("expected a user-owned worker.conf");
    }
}
void lock(const Fd& fd) {
    while (flock(fd.value, LOCK_EX) != 0) {
        if (errno != EINTR) fail("lock worker.conf");
    }
}
std::string read_all(const Fd& fd) {
    constexpr size_t limit = 1024 * 1024;
    std::string out;
    char buffer[4096];
    for (;;) {
        auto n = read(fd.value, buffer, sizeof buffer);
        if (n < 0 && errno == EINTR) continue;
        if (n < 0) fail("read worker.conf");
        if (n == 0) return out;
        if (out.size() + static_cast<size_t>(n) > limit) throw std::runtime_error("worker.conf exceeds bounded editor size");
        out.append(buffer, static_cast<size_t>(n));
    }
}
bool utf8(std::string_view text) {
    for (size_t i = 0; i < text.size();) {
        auto lead = static_cast<unsigned char>(text[i++]);
        if (lead < 0x80) continue;
        unsigned count = 0, code = 0, minimum = 0;
        if (lead >= 0xc2 && lead <= 0xdf) { count = 1; code = lead & 0x1f; minimum = 0x80; }
        else if (lead >= 0xe0 && lead <= 0xef) { count = 2; code = lead & 0x0f; minimum = 0x800; }
        else if (lead >= 0xf0 && lead <= 0xf4) { count = 3; code = lead & 7; minimum = 0x10000; }
        else return false;
        if (i + count > text.size()) return false;
        while (count--) {
            auto c = static_cast<unsigned char>(text[i++]);
            if ((c & 0xc0) != 0x80) return false;
            code = (code << 6) | (c & 0x3f);
        }
        if (code < minimum || code > 0x10ffff || (code >= 0xd800 && code <= 0xdfff)) return false;
    }
    return true;
}
std::vector<std::string_view> splitlines(std::string_view text) {
    // Python's original read_text().splitlines() accepted CRLF and Unicode
    // line boundaries, then rewrote them as LF. Preserve that exact behavior.
    std::vector<std::string_view> rows;
    size_t start = 0;
    for (size_t i = 0; i < text.size();) {
        size_t width = 0;
        const auto c = static_cast<unsigned char>(text[i]);
        if (c == '\r') width = (i + 1 < text.size() && text[i+1] == '\n') ? 2 : 1;
        else if (c == '\n' || c == '\v' || c == '\f' || (c >= 0x1c && c <= 0x1e)) width = 1;
        else if (text.substr(i, 2) == "\xc2\x85") width = 2;
        else if (text.substr(i, 3) == "\xe2\x80\xa8" || text.substr(i, 3) == "\xe2\x80\xa9") width = 3;
        if (width) { rows.push_back(text.substr(start, i-start)); i += width; start = i; }
        else ++i;
    }
    if (start < text.size()) rows.push_back(text.substr(start));
    return rows;
}
struct Temp {
    fs::path path;
    Fd fd;
    struct stat identity{};
    bool published = false;
    static int create(std::string& pattern) {
        int fd = mkstemp(pattern.data());
        if (fd < 0) fail("create private temporary file");
        return fd;
    }
    explicit Temp(std::string pattern) : path(), fd(create(pattern)) {
        path = pattern;
        if (fstat(fd.value, &identity) != 0) fail("inspect private temporary file");
    }
    ~Temp() {
        if (published) return;
        struct stat current{};
        if (lstat(path.c_str(), &current) == 0 && S_ISREG(current.st_mode) && same(identity, current)) {
            unlink(path.c_str());
        }
    }
};
void write_all(const Fd& fd, std::string_view text) {
    while (!text.empty()) {
        const auto n = write(fd.value, text.data(), text.size());
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) fail("write worker.conf");
        text.remove_prefix(static_cast<size_t>(n));
    }
    if (fsync(fd.value) != 0) fail("sync worker.conf");
}
bool update(const fs::path& given) {
    const auto parent = fs::canonical(given.parent_path());
    const auto name = given.filename();
    Fd parent_fd(open(parent.c_str(), O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC));
    Fd original(openat(parent_fd.value, name.c_str(), O_RDONLY | O_NOFOLLOW | O_CLOEXEC));
    struct stat identity{}, current{};
    if (fstat(original.value, &identity) != 0) fail("inspect worker.conf");
    owned(identity);
    lock(original);
    if (fstatat(parent_fd.value, name.c_str(), &current, AT_SYMLINK_NOFOLLOW) != 0 ||
        !same(identity, current)) throw std::runtime_error("worker.conf changed concurrently");
    const auto text = read_all(original);
    if (!utf8(text)) throw std::runtime_error("worker.conf is not valid UTF-8");
    auto rows = splitlines(text);
    size_t original_count = 0, scoped_count = 0;
    for (auto row : rows) {
        if (row == setup) ++original_count;
        if (row == scoped) ++scoped_count;
    }
    if (scoped_count == 1 && original_count == 0) return false;
    if (original_count != 1 || scoped_count != 0) throw std::runtime_error("unrecognized container setup command");
    std::string replacement;
    for (auto row : rows) {
        replacement += row == setup ? scoped : row;
        replacement += '\n';
    }
    Temp temp((parent / ".control-worker-XXXXXX").string());
    if (fchmod(temp.fd.value, 0600) != 0) fail("set temporary permissions");
    write_all(temp.fd, replacement);
    Fd observed(openat(parent_fd.value, name.c_str(), O_RDONLY | O_NOFOLLOW | O_CLOEXEC));
    if (fstat(observed.value, &current) != 0) fail("inspect worker.conf");
    owned(current);
    if (!same(identity, current) || read_all(observed) != text) throw std::runtime_error("worker.conf changed concurrently");
    struct stat pending{}, pending_path{}, parent_identity{}, parent_now{};
    if (fstat(temp.fd.value, &pending) != 0 || fstat(parent_fd.value, &parent_identity) != 0 ||
        stat(parent.c_str(), &parent_now) != 0 || !same(parent_identity, parent_now) ||
        fstatat(parent_fd.value, temp.path.filename().c_str(), &pending_path, AT_SYMLINK_NOFOLLOW) != 0 ||
        !same(pending, pending_path) || fstatat(parent_fd.value, name.c_str(), &current, AT_SYMLINK_NOFOLLOW) != 0 ||
        !same(identity, current)) throw std::runtime_error("worker.conf changed concurrently");
    if (renameat(parent_fd.value, temp.path.filename().c_str(), parent_fd.value, name.c_str()) != 0) fail("publish worker.conf");
    temp.published = true;
    if (fsync(parent_fd.value) != 0) fail("sync worker.conf directory");
    return true;
}
#ifndef CONTROL_WORKER_SETUP_TEST
int reload() {
    pid_t child{};
    char command[] = "systemctl", user[] = "--user", daemon_reload[] = "daemon-reload";
    char* argv[] = {command, user, daemon_reload, nullptr};
    const int result = posix_spawnp(&child, command, nullptr, nullptr, argv, environ);
    if (result != 0) { errno = result; fail("start systemctl"); }
    int status{};
    while (waitpid(child, &status, 0) < 0) {
        if (errno != EINTR) fail("wait for systemctl");
    }
    return WIFEXITED(status) ? WEXITSTATUS(status) : 1;
}
#endif
int main(int argc, char** argv) {
    try {
#ifdef CONTROL_WORKER_SETUP_TEST
        if (argc != 2) throw std::runtime_error("Expected one private fixture path");
        std::cout << (update(argv[1]) ? "changed" : "unchanged") << '\n';
        return 0;
#else
        (void)argv;
        if (argc != 1) throw std::runtime_error("isolate-worker-setup accepts no arguments");
        const char* home = std::getenv("HOME");
        if (!home || !*home) throw std::runtime_error("HOME required");
        if (!update(fs::path(home) / ".config/systemd/user/control.service.d/worker.conf")) return 0;
        return reload(); // exactly one reload only after an acknowledged mutation
#endif
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
