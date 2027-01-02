// Build-only Control plugin manifest generator. No runtime dependencies or credentials.
#include <cerrno>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <iostream>
#include <stdexcept>
#include <string>
#include <string_view>
#include <fcntl.h>
#include <linux/fs.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>
namespace fs = std::filesystem;
[[noreturn]] void fail(std::string_view operation) {
    const int code = errno;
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
struct Stage {
    fs::path path;
    struct stat identity{};
    bool owned = false;
    bool published = false;
    explicit Stage(const fs::path& parent) {
        std::string pattern = (parent / ".control-plugin-XXXXXXXX").string();
        if (!mkdtemp(pattern.data())) fail("create private stage");
        path = pattern;
        if (lstat(path.c_str(), &identity) != 0) fail("inspect private stage");
        owned = S_ISDIR(identity.st_mode) && identity.st_uid == geteuid() && (identity.st_mode & 0777) == 0700;
        if (!owned) throw std::runtime_error("Unexpected private stage identity");
    }
    ~Stage() {
        if (!owned || published) return;
        struct stat present{};
        if (lstat(path.c_str(), &present) == 0 && S_ISDIR(present.st_mode) && same(identity, present)) {
            std::error_code error;
            fs::remove_all(path, error);
            if (error) std::cerr << "Could not retire private staging directory.\n";
        }
    }
};
bool within(const fs::path& root, const fs::path& destination) {
    auto a = root.begin();
    auto b = destination.begin();
    while (a != root.end() && b != destination.end() && *a == *b) { ++a; ++b; }
    return a == root.end();
}
void sync_directory(const fs::path& dir) {
    Fd fd(open(dir.c_str(), O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW));
    if (fsync(fd.value) != 0) fail("sync directory");
}
void manifest(const fs::path& root, const fs::path& relative, std::string_view text) {
    const auto file = root / relative;
    fs::create_directories(file.parent_path());
    Fd fd(open(file.c_str(), O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC | O_NOFOLLOW, 0600));
    if (fchmod(fd.value, 0600) != 0) fail("set manifest permissions");
    while (!text.empty()) {
        const auto bytes = write(fd.value, text.data(), text.size());
        if (bytes < 0 && errno == EINTR) continue;
        if (bytes <= 0) fail("write manifest");
        text.remove_prefix(static_cast<std::size_t>(bytes));
    }
    if (fsync(fd.value) != 0) fail("sync manifest");
    sync_directory(file.parent_path());
}

constexpr std::string_view plugin_json = R"CONTROL({
  "name": "rc",
  "version": "0.1.0",
  "description": "Run commands and edit files in a user-started session. Discover file transfer, phone controls, and Android integrations with mcp_get. Use js to filter tool output and run read-only queries in QuickJS.",
  "mcpServers": "./.mcp.json",
  "interface": {
    "displayName": "rc",
    "shortDescription": "Run commands, edit files, and control Android.",
    "defaultPrompt": [
      "Check my phone connection",
      "Show the Android browser controls"
    ]
  }
}
)CONTROL";

constexpr std::string_view mcp_json = R"CONTROL({
  "mcpServers": {
    "rc": {
      "type": "http",
      "url": "http://127.0.0.1:8766/mcp",
      "bearer_token_env_var": "RC_MCP_TOKEN"
    }
  }
}
)CONTROL";

constexpr std::string_view market_json = R"CONTROL({
  "name": "rc",
  "interface": {
    "displayName": "control"
  },
  "plugins": [
    {
      "name": "rc",
      "source": {
        "source": "local",
        "path": "./plugins/rc"
      },
      "policy": {
        "installation": "AVAILABLE",
        "authentication": "ON_INSTALL"
      },
      "category": "Developer Tools"
    }
  ]
}
)CONTROL";
int main(int argc, char** argv) {
    try {
        if (argc != 3 || !fs::path(argv[1]).is_absolute() || !fs::path(argv[2]).is_absolute()) {
            throw std::runtime_error("Usage: package-plugin /absolute/android-source-root /absolute/new/distribution-directory");
        }
        const auto root = fs::canonical(argv[1]);
        if (!fs::is_regular_file(root / "scripts/package-plugin.cpp")) {
            throw std::runtime_error("Expected the Control Android source root");
        }
        auto requested = fs::path(argv[2]).lexically_normal();
        if (requested.filename().empty()) requested = requested.parent_path();
        if (requested == requested.root_path() || requested.filename().empty()) {
            throw std::runtime_error("Expected a new distribution directory");
        }
        const auto parent = fs::canonical(requested.parent_path());
        const auto destination = parent / requested.filename();
        if (within(root, destination)) {
            throw std::runtime_error("Generate plugin distributions outside the source checkout.");
        }
        Fd parent_fd(open(parent.c_str(), O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC));
        struct stat parent_identity{};
        if (fstat(parent_fd.value, &parent_identity) != 0) fail("inspect destination parent");
        struct stat existing{};
        if (fstatat(parent_fd.value, requested.filename().c_str(), &existing, AT_SYMLINK_NOFOLLOW) == 0) {
            throw std::runtime_error("Destination already exists");
        }
        if (errno != ENOENT) fail("inspect destination");
        Stage stage(parent);
        const auto stage_name = stage.path.filename();
        struct stat check{};
        if (fstatat(parent_fd.value, stage_name.c_str(), &check, AT_SYMLINK_NOFOLLOW) != 0 ||
            !same(stage.identity, check)) throw std::runtime_error("Destination parent changed");
        manifest(stage.path, "plugins/rc/.codex-plugin/plugin.json", plugin_json);
        manifest(stage.path, "plugins/rc/.mcp.json", mcp_json);
        manifest(stage.path, ".agents/plugins/marketplace.json", market_json);
        sync_directory(stage.path / "plugins/rc");
        sync_directory(stage.path / "plugins");
        sync_directory(stage.path / ".agents");
        sync_directory(stage.path);
        struct stat parent_now{}, stage_now{};
        if (stat(parent.c_str(), &parent_now) != 0 || !same(parent_identity, parent_now) ||
            fstatat(parent_fd.value, stage_name.c_str(), &stage_now, AT_SYMLINK_NOFOLLOW) != 0 ||
            !same(stage.identity, stage_now)) throw std::runtime_error("Destination parent changed");
        if (syscall(SYS_renameat2, parent_fd.value, stage_name.c_str(), parent_fd.value,
            requested.filename().c_str(), RENAME_NOREPLACE) != 0) fail("publish new distribution");
        stage.published = true;
        if (fsync(parent_fd.value) != 0) fail("sync destination parent");
        std::cout << "Generated plugin distribution (three manifests; no credentials).\n";
        return 0;
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
