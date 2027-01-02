# Control plugin distribution

From the Android source root, generate the plugin host's required manifests outside this source checkout using make and a native C++17 compiler:

```sh
make -f scripts/Makefile package-plugin CONTROL_PLUGIN_DEST=/absolute/path/to/new-control-plugin-distribution
```

The parent directory must exist; the distribution directory must not. The
generator preserves the plugin, MCP server and marketplace contracts, including
the `RC_MCP_TOKEN` environment-variable reference. It never embeds the token.
Use the generated distribution with the plugin host. Generation does not change
an installed plugin or start a server.
