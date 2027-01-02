# Build-only native Control worker setup. Run from the repository root.
.PHONY: isolate-worker-setup test-isolate-worker-setup
isolate-worker-setup:
	@set -eu; \
	root=$$(pwd -P); test -f "$$root/desktop/packaging/isolate-worker-setup.cpp"; \
	native=$$(mktemp -d); \
	trap 'rm -rf -- "$$native"' 0; trap 'exit 1' HUP INT TERM; \
	$(CXX) -std=c++17 -O2 -Wall -Wextra -Werror "$$root/desktop/packaging/isolate-worker-setup.cpp" -o "$$native/isolate-worker-setup"; \
	"$$native/isolate-worker-setup"

# Test variant has no systemctl invocation or default HOME path.
test-isolate-worker-setup:
	@set -eu; \
	root=$$(pwd -P); test -f "$$root/desktop/packaging/isolate-worker-setup.cpp"; \
	native=$$(mktemp -d); \
	trap 'rm -rf -- "$$native"' 0; trap 'exit 1' HUP INT TERM; \
	$(CXX) -std=c++17 -O2 -Wall -Wextra -Werror -DCONTROL_WORKER_SETUP_TEST "$$root/desktop/packaging/isolate-worker-setup.cpp" -o "$$native/fixture"; \
	printf '%s\n' '[Service]' 'ExecStartPre=%h/.local/bin/dc-container --setup-only' 'Environment=ONE=1' > "$$native/worker.conf"; \
	printf '%s\n' '[Service]' 'ExecStartPre=/usr/bin/systemd-run --user --scope --collect --quiet --description=Control-container-setup -- %h/.local/bin/dc-container --setup-only' 'Environment=ONE=1' > "$$native/expected"; \
	test "$$("$$native/fixture" "$$native/worker.conf")" = changed; \
	cmp "$$native/expected" "$$native/worker.conf"; \
	test "$$("$$native/fixture" "$$native/worker.conf")" = unchanged; \
	ln -s "$$native/worker.conf" "$$native/link.conf"; \
	if "$$native/fixture" "$$native/link.conf"; then exit 1; fi; \
	cmp "$$native/expected" "$$native/worker.conf"; \
	printf '%s\n' NATIVE_WORKER_SETUP_FIXTURE_PASS
