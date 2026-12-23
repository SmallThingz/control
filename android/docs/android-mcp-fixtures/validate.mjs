#!/usr/bin/env node
// Run native fixture data against production source in two small host drivers.
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import { fileURLToPath } from 'node:url';
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { parseArgs } from 'node:util';
import discovery from './plugin-discovery-v1.mjs';
import descriptions from './description-v1.mjs';
import numeric from './numeric-boundaries-v1.mjs';
import { assertFixtureCoverage, parseDriverCounts, markPassed } from './coverage.mjs';

const DEFAULT_REF = 'b92f82f761bf0555a9b7cb08c3a4f69f20652142';
const fixtures = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(fixtures, '../..');
const rustPaths = {
  provider: 'native/bridge/src/mcp_provider.rs',
  modules: 'native/bridge/src/tools/modules.rs',
  helpers: 'native/bridge/src/tools.rs',
};
const kotlinPaths = {
  normalizer: 'app/src/main/java/dev/aicore/app/phone/mcp/AndroidMcpDescription.kt',
  parser: 'app/src/main/java/dev/aicore/app/phone/PhoneAction.kt',
  reportBudget: 'app/src/main/java/dev/aicore/app/phone/PhoneSession.kt',
  exception: 'app/src/main/java/dev/aicore/app/phone/mcp/AndroidMcpException.kt',
};
const fixtureModules = {
  'plugin-discovery-v1.mjs': discovery,
  'description-v1.mjs': descriptions,
  'numeric-boundaries-v1.mjs': numeric,
};
const fixtureData = { discovery, descriptions, numeric };
const read = file => fs.readFileSync(file, 'utf8');
const digest = file => createHash('sha256').update(fs.readFileSync(file)).digest('hex');
const run = (argv, env = process.env) => execFileSync(argv[0], argv.slice(1), {
  cwd: root, env, encoding: 'utf8', maxBuffer: 16 * 1024 * 1024,
  stdio: ['ignore', 'pipe', 'inherit'],
});
const git = (...argv) => run(['git', '-C', root, ...argv]).trim();

function topLevelBlock(source, pattern) {
  // Extract existing declarations verbatim. Never maintain a second validator.
  const matches = [...source.matchAll(new RegExp(pattern, 'gm'))];
  if (matches.length !== 1) throw new Error(`Expected one production declaration: ${pattern}`);
  const start = matches[0].index;
  const end = source.indexOf('\n}', start);
  if (end < 0) throw new Error(`Missing production declaration terminator: ${pattern}`);
  return source.slice(start, end + 2);
}

function rustFunction(source, name) {
  return topLevelBlock(source, `^(?:pub(?:\\([^)]*\\))? )?fn ${name}\\b`);
}

function cachedJar(cache, group, artifact, version) {
  const base = path.join(cache, group, artifact, version);
  const matches = fs.existsSync(base) ? fs.readdirSync(base, { withFileTypes: true })
    .filter(entry => entry.isDirectory())
    .flatMap(entry => fs.readdirSync(path.join(base, entry.name))
      .filter(name => name.endsWith('.jar'))
      .map(name => path.join(base, entry.name, name))) : [];
  if (matches.length !== 1) {
    throw new Error(`Expected one cached ${group}:${artifact}:${version}; found ${matches.length}. No download attempted.`);
  }
  return matches[0];
}

function executable(name, fallback = name) {
  return (process.env.PATH ?? '').split(path.delimiter)
    .map(dir => path.resolve(dir, name))
    .find(file => {
      try { fs.accessSync(file, fs.constants.X_OK); return fs.statSync(file).isFile(); }
      catch { return false; }
    }) ?? fallback;
}

export function createOutput(requested) {
  if (requested !== undefined && !path.isAbsolute(requested)) {
    throw new Error('Output must be a new absolute path outside the checkout');
  }
  const output = requested === undefined
    ? path.join(path.resolve(os.tmpdir()), 'plugin-fixture-validation-')
    : path.resolve(requested);
  const checkout = fs.realpathSync(root);
  if ([root, checkout].some(dir => output === dir || output.startsWith(dir + path.sep))) {
    throw new Error('Output must be outside the checkout');
  }
  // Validate existing ancestors before writing anything. Reject symlink aliases,
  // foreign owners, and non-sticky shared writable directories (including parents).
  let ancestor = path.dirname(output);
  for (;;) {
    try { fs.lstatSync(ancestor); break; }
    catch (error) {
      if (error.code !== 'ENOENT') throw error;
      ancestor = path.dirname(ancestor);
    }
  }
  for (let dir = ancestor; ; dir = path.dirname(dir)) {
    const stat = fs.lstatSync(dir);
    if (!stat.isDirectory() || stat.isSymbolicLink()) throw new Error('Output ancestors must be directories without symlinks');
    if (typeof process.getuid === 'function' && stat.uid !== process.getuid() && stat.uid !== 0) {
      throw new Error('Output ancestor has an untrusted owner');
    }
    if ((stat.mode & 0o022) && !(stat.mode & 0o1000)) throw new Error('Output ancestor is shared writable without the sticky bit');
    if (dir === path.dirname(dir)) break;
  }
  fs.mkdirSync(path.dirname(output), { recursive: true, mode: 0o700 });
  if (requested === undefined) return fs.mkdtempSync(output);
  fs.mkdirSync(output, { mode: 0o700 }); // Existing files/directories/symlinks fail.
  return output;
}

const shellQuote = value => `'${value.replaceAll("'", "'\\''")}'`;
const tableCell = value => String(value).replaceAll('|', '\\|').replaceAll('\n', '<br>');
function recordMarkdown(report) {
  const rows = [];
  function flatten(value, prefix) {
    if (value && typeof value === 'object') {
      for (const [key, item] of Object.entries(value)) flatten(item, prefix ? `${prefix}.${key}` : key);
    } else rows.push(`| \`${prefix}\` | ${tableCell(value)} |`);
  }
  const { commands, ...metadata } = report;
  flatten(metadata, '');
  return '# Host fixture validation\n\n| Field | Value |\n| --- | --- |\n' + rows.join('\n') +
    '\n\n## Exact commands\n\nRun from the repository root with the recorded environment overrides.\n\n' +
    commands.map((argv, i) => `### Command ${i + 1}\n\n\`\`\`sh\n${argv.map(shellQuote).join(' ')}\n\`\`\`\n`).join('\n');
}

function main() {
  const { values: args } = parseArgs({ options: {
    'source-ref': { type: 'string', default: DEFAULT_REF },
    'output-dir': { type: 'string' },
    cargo: { type: 'string', default: executable('cargo', path.join(os.homedir(), '.cargo/bin/cargo')) },
    java: { type: 'string', default: executable('java') },
    'gradle-cache': { type: 'string', default: path.join(process.env.GRADLE_USER_HOME ?? path.join(os.homedir(), '.gradle'), 'caches/modules-2/files-2.1') },
    'prepare-only': { type: 'boolean', default: false },
    help: { type: 'boolean', short: 'h', default: false },
  } });
  if (args.help) {
    console.log(`Usage: node docs/android-mcp-fixtures/validate.mjs [options]
  --source-ref REV       Production Git revision (default: ${DEFAULT_REF})
  --output-dir PATH      New absolute directory outside the checkout
  --cargo PATH           Cached Cargo executable
  --java PATH            Host Java executable
  --gradle-cache PATH    Existing Gradle modules-2/files-2.1 cache
  --prepare-only        Bind sources and write commands without compiling
  --help, -h            Show this help`);
    return;
  }
  const sourceRef = git('rev-parse', '--verify', '--end-of-options', `${args['source-ref']}^{commit}`);
  const output = createOutput(args['output-dir']);
  console.log(`Validation directory: ${output}`);
  const report = {
    status: 'prepared', source_ref: sourceRef,
    runner_sha256: digest(fileURLToPath(import.meta.url)),
    coverage_sha256: digest(path.join(fixtures, 'coverage.mjs')),
    drivers: Object.fromEntries(['FixtureMain.rs', 'FixtureMain.kt'].map(name => [name, { sha256: digest(path.join(fixtures, name)) }])),
    fixtures: Object.fromEntries(Object.keys(fixtureModules).map(name => [name, { sha256: digest(path.join(fixtures, name)) }])),
    source_bindings: {}, commands: [],
    scope: 'Host production-source fixture checks only. No full bridge/app build, Gradle invocation, Android runtime, network, UI, transport or stateful authorization QA.',
  };
  const record = path.join(output, 'validation.md');
  const save = () => fs.writeFileSync(record, recordMarkdown(report));
  try {
    assertFixtureCoverage(fixtureData);
    const disk = fs.statfsSync(output);
    if (!args['prepare-only'] && disk.bavail * disk.bsize < 64 * 1024 * 1024) {
      throw new Error('Need at least 64 MiB free on the output filesystem for isolated host compilation; use --prepare-only');
    }
    function source(file) {
      const value = run(['git', '-C', root, 'show', `${sourceRef}:${file}`]);
      report.source_bindings[file] = { git_blob: git('rev-parse', `${sourceRef}:${file}`) };
      return value;
    }
    // These are generated JSON protocol payloads, not checked-in fixture data.
    // The JVM creates numeric reports itself so JS never rounds their numbers.
    const wirePaths = {};
    for (const [name, data] of Object.entries(fixtureModules)) {
      wirePaths[name] = path.join(output, name.replace(/\.mjs$/, '.json'));
      fs.writeFileSync(wirePaths[name], JSON.stringify(data));
    }
    const rust = path.join(output, 'rust');
    const src = path.join(rust, 'src');
    fs.mkdirSync(src, { recursive: true });
    fs.writeFileSync(path.join(src, 'mcp_provider.rs'), source(rustPaths.provider));
    let modules = source(rustPaths.modules);
    for (const name of ['discover_tool', 'call_tool']) modules = modules.replace(rustFunction(modules, name), '');
    const oldImport = 'JsonObject, MODES, Tool, ToolAnnotations, ToolReply, Value, flag, json, object, proof_schema,';
    if (modules.split(oldImport).length !== 2) throw new Error('Production module import layout changed; review source binding');
    modules = modules.replace(oldImport, 'JsonObject, MODES, ToolReply, Value, flag, json, object, proof_schema,');
    fs.writeFileSync(path.join(src, 'modules.rs'), modules);
    const helpers = source(rustPaths.helpers);
    const modes = [...helpers.matchAll(/^const MODES:.*;$/gm)];
    if (modes.length !== 1) throw new Error('Expected one production MODES declaration');
    const boundHelpers = modes[0][0] + '\n' + ['object', 'proof_schema', 'queued', 'flag', 'string']
      .map(name => rustFunction(helpers, name)).join('\n\n');
    fs.writeFileSync(path.join(src, 'main.rs'), read(path.join(fixtures, 'FixtureMain.rs')).replace('// PRODUCTION_HELPERS', () => boundHelpers));
    fs.writeFileSync(path.join(rust, 'Cargo.toml'), `[package]
name = "control-doc-fixture-validator"
version = "0.0.0"
edition = "2024"
[dependencies]
serde = { version = "=1.0.229", features = ["derive"] }
serde_json = "=1.0.154"
[profile.dev]
debug = 0
incremental = false
`);
    const kotlin = path.join(output, 'kotlin');
    fs.mkdirSync(kotlin);
    fs.writeFileSync(path.join(kotlin, 'AndroidMcpDescription.kt'), source(kotlinPaths.normalizer));
    const requestType = topLevelBlock(source(kotlinPaths.parser), '^internal sealed interface PhoneMcpProviderRequest \\{');
    fs.writeFileSync(path.join(kotlin, 'PhoneMcpProviderRequest.kt'), 'package dev.aicore.app.phone\nimport org.json.JSONObject\n\n' + requestType + '\n');
    fs.writeFileSync(path.join(kotlin, 'AndroidMcpException.kt'), source(kotlinPaths.exception));
    const reportHelper = topLevelBlock(source(kotlinPaths.reportBudget), '^internal fun phoneMcpProviderReport\\b');
    fs.writeFileSync(path.join(kotlin, 'PhoneMcpReportBudget.kt'), 'package dev.aicore.app.phone\nimport org.json.JSONObject\nimport dev.aicore.app.phone.mcp.AndroidMcpException\n\n' + reportHelper + '\n');
    fs.copyFileSync(path.join(fixtures, 'FixtureMain.kt'), path.join(kotlin, 'FixtureMain.kt'));
    const cache = path.resolve(args['gradle-cache'].replace(/^~(?=\/|$)/, os.homedir()));
    const jar = (group, artifact, version) => cachedJar(cache, group, artifact, version);
    const stdlib = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.21');
    const annotations = jar('org.jetbrains', 'annotations', '23.0.0');
    const jsonJar = jar('org.json', 'json', '20250517');
    const compilerCp = ['kotlin-compiler-embeddable', 'kotlin-script-runtime', 'kotlin-daemon-embeddable']
      .map(artifact => jar('org.jetbrains.kotlin', artifact, '2.4.21'));
    compilerCp.push(stdlib, annotations, jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm', '1.9.0'), jar('org.jetbrains.kotlin', 'kotlin-reflect', '1.6.10'));
    const classes = path.join(kotlin, 'classes');
    fs.mkdirSync(classes);
    const cargo = args.cargo.includes(path.sep) ? path.resolve(args.cargo) : args.cargo;
    report.environment_overrides = {
      TMPDIR: output, CARGO_TARGET_DIR: path.join(rust, 'target'), CARGO_INCREMENTAL: '0',
      PATH: path.dirname(cargo) + path.delimiter + (process.env.PATH ?? ''),
    };
    const env = { ...process.env, ...report.environment_overrides };
    const java = [args.java, '-Xmx256m', '-XX:-UsePerfData', `-Djava.io.tmpdir=${output}`];
    const numericReports = path.join(output, 'numeric-reports.json');
    const numericResults = path.join(output, 'numeric-boundary-results.json');
    const rustCommand = [cargo, 'run', '--offline', '--quiet', '--jobs', '1', '--manifest-path', path.join(rust, 'Cargo.toml'), '--', wirePaths['plugin-discovery-v1.mjs'], numericReports, numericResults];
    const compileCommand = [...java, '-cp', compilerCp.join(path.delimiter), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-classpath', [stdlib, annotations, jsonJar].join(path.delimiter), '-d', classes,
      ...['AndroidMcpDescription.kt', 'PhoneMcpProviderRequest.kt', 'FixtureMain.kt', 'AndroidMcpException.kt', 'PhoneMcpReportBudget.kt'].map(name => path.join(kotlin, name))];
    const kotlinCommand = [...java, '-cp', [classes, stdlib, jsonJar].join(path.delimiter), 'dev.aicore.app.phone.FixtureMainKt', wirePaths['description-v1.mjs'], wirePaths['plugin-discovery-v1.mjs'], wirePaths['numeric-boundaries-v1.mjs'], numericReports];
    report.commands = [compileCommand, kotlinCommand, rustCommand];
    save();
    if (args['prepare-only']) {
      console.log(`Prepared commands only; no validation run. See ${record}`);
      return;
    }
    run(compileCommand, env);
    report.kotlin_counts = parseDriverCounts('kotlin', run(kotlinCommand, env));
    console.log(`Kotlin fixture evaluations: ${Object.values(report.kotlin_counts).reduce((a, b) => a + b, 0)}`);
    report.rust_counts = parseDriverCounts('rust', run(rustCommand, env));
    report.numeric_boundary_results = JSON.parse(read(numericResults));
    console.log(`Rust fixture evaluations: ${Object.values(report.rust_counts).reduce((a, b) => a + b, 0)}`);
    fs.copyFileSync(path.join(rust, 'target/debug/control-doc-fixture-validator'), path.join(rust, 'validate-fixtures'));
    fs.rmSync(path.join(rust, 'target'), { recursive: true });
    markPassed(report, fixtureData);
  } catch (error) {
    report.status = 'failed';
    report.failure = error.message;
    throw error;
  } finally {
    save();
  }
  console.log(`Source bindings, exact commands and counts: ${record}`);
}

if (process.argv[1] && fs.realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try { main(); }
  catch (error) { console.error(error.message); process.exitCode = 1; }
}
