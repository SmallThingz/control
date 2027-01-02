# Native, build-only Control packaging helpers.
.PHONY: package-plugin
export CONTROL_PLUGIN_DEST
package-plugin:
	@set -eu; \
	root=$$(pwd -P); test -f "$$root/scripts/package-plugin.cpp"; \
	test -n "$$CONTROL_PLUGIN_DEST"; \
	native=$$(mktemp -d); \
	trap 'rm -rf -- "$$native"' 0; trap 'exit 1' HUP INT TERM; \
	$(CXX) -std=c++17 -O2 -Wall -Wextra -Werror "$$root/scripts/package-plugin.cpp" -o "$$native/package-plugin"; \
	"$$native/package-plugin" "$$root" "$$CONTROL_PLUGIN_DEST"
