# Ordinary platform asset tasks. JavaScript bundler configuration is separate.
.PHONY: vendor-assets icons
vendor-assets:
	@set -eu; \
	root="$$CONTROL_VENDOR_ROOT"; output="$$CONTROL_VENDOR_OUTPUT"; \
	test -d "$$root/extension"; test -d "$$output"; \
	modules="$$root/node_modules"; \
	mkdir -p -- "$$output/bezier-easing"; \
	cp -- "$$modules/bezier-easing/dist/bezier-easing.min.js" "$$output/bezier-easing/bezier-easing.min.js"; \
	cp -- "$$modules/bezier-easing/LICENSE" "$$output/bezier-easing/LICENSE"; \
	if [ "$${CONTROL_KOKORO:-}" = 1 ]; then \
		kokoro="$$output/kokoro"; mkdir -p -- "$$kokoro"; \
		native=$$(mktemp -d "$${TMPDIR:-/tmp}/control-kokoro.XXXXXXXX"); \
		trap 'rm -rf -- "$$native"' 0; trap 'exit 1' HUP INT TERM; \
		"$${CXX:-c++}" -std=c++17 -O2 -Wall -Wextra -Werror \
			"$$root/extension/build-tools/build-kokoro.cpp" -lpcre2-8 -o "$$native/build-kokoro"; \
		"$$native/build-kokoro" "$$modules/kokoro-js/dist/kokoro.web.js" "$$kokoro/kokoro.js"; \
		wasm="$$modules/@huggingface/transformers/dist/ort-wasm-simd-threaded.jsep.wasm"; \
		if ! printf '%s  %s\n' c46655e8a94afc45338d4cb2b840475f88e5012d524509916e505079c00bfa39 "$$wasm" | sha256sum -c --status; then \
			echo 'Unexpected pinned Kokoro WASM runtime.' >&2; exit 1; \
		fi; \
		gzip -n -9 -c -- "$$wasm" > "$$kokoro/ort-wasm-simd-threaded.jsep.wasm.gz"; \
		: > "$$kokoro/LICENSES.txt"; first=1; \
		for pkg in kokoro-js @huggingface/transformers onnxruntime-web onnxruntime-common phonemizer @huggingface/jinja; do \
			for name in LICENSE LICENSE.md LICENSE.txt; do \
				license="$$modules/$$pkg/$$name"; \
				if [ -f "$$license" ] && [ -r "$$license" ]; then \
					if [ -s "$$license" ]; then \
						if [ "$$first" = 0 ]; then printf '\n\n' >> "$$kokoro/LICENSES.txt"; fi; \
						printf '%s\n' "$$pkg" >> "$$kokoro/LICENSES.txt"; \
						cat -- "$$license" >> "$$kokoro/LICENSES.txt"; first=0; break; \
					fi; \
				fi; \
			done; \
		done; \
	fi

icons:
	@set -eu; \
	root="$$CONTROL_VENDOR_ROOT"; output="$$CONTROL_VENDOR_OUTPUT"; \
	test -d "$$root/extension"; test -d "$$output"; \
	for size in 16 32 48 128; do \
		rsvg-convert -w "$$size" -h "$$size" -o "$$output/icon$$size.png" "$$root/extension/icon.svg"; \
	done
