#!/usr/bin/env node
// Plugin hosts require JSON manifests. Generate them in a separate distribution,
// rather than keeping generated manifests in the application source tree.
import { mkdir, writeFile, realpath, rm } from 'node:fs/promises';
import { resolve, relative, dirname, basename, isAbsolute } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = await realpath(resolve(dirname(fileURLToPath(import.meta.url)), '..'));
const requested = process.argv.slice(2);
if (requested.length !== 1 || !isAbsolute(requested[0])) {
  throw new Error('Usage: node scripts/package-plugin.mjs /absolute/new/distribution-directory');
}
const normalized = resolve(requested[0]);
const destination = resolve(await realpath(dirname(normalized)), basename(normalized));
const within = relative(root, destination);
if (!within || (!within.startsWith('..' + '/') && within !== '..' && !isAbsolute(within))) {
  throw new Error('Generate plugin distributions outside the source checkout.');
}
await mkdir(destination, { mode: 0o700 }); // Exclusive: never overwrite a distribution.
try {
  const manifests = new Map([
    ['plugins/rc/.codex-plugin/plugin.json', {
      name: 'rc', version: '0.1.0',
      description: 'Run commands and edit files in a user-started session. Discover file transfer, phone controls, and Android integrations with mcp_get. Use js to filter tool output and run read-only queries in QuickJS.',
      mcpServers: './.mcp.json',
      interface: { displayName: 'rc', shortDescription: 'Run commands, edit files, and control Android.',
        defaultPrompt: ['Check my phone connection', 'Show the Android browser controls'] },
    }],
    ['plugins/rc/.mcp.json', { mcpServers: { rc: {
      type: 'http', url: 'http://127.0.0.1:8766/mcp', bearer_token_env_var: 'RC_MCP_TOKEN',
    } } }],
    ['.agents/plugins/marketplace.json', {
      name: 'rc', interface: { displayName: 'control' }, plugins: [{
        name: 'rc', source: { source: 'local', path: './plugins/rc' },
        policy: { installation: 'AVAILABLE', authentication: 'ON_INSTALL' }, category: 'Developer Tools',
      }],
    }],
  ]);
  for (const [name, value] of manifests) {
    const target = resolve(destination, name);
    await mkdir(dirname(target), { recursive: true });
    await writeFile(target, JSON.stringify(value, null, 2) + '\n', { flag: 'wx', mode: 0o600 });
  }
  console.log('Generated plugin distribution (three manifests; no credentials).');
} catch (error) {
  await rm(destination, { recursive: true, force: true });
  throw error;
}
