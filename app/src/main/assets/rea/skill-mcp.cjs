// Keep chat on the same static REA operations available in the Files UI.
const { spawn, execFile } = require('node:child_process');
const { realpathSync, statSync, writeFileSync } = require('node:fs');
const { isAbsolute, relative, resolve, sep } = require('node:path');
const readline = require('node:readline');

const [entrypoint, workspace] = process.argv.slice(2);
const root = realpathSync(workspace);
const allowed = new Set([
  'inspect_artifact', 'analyze_javascript_application', 'inspect_managed_artifact',
  'inspect_pe_resources', 'inspect_go_binary', 'inspect_rust_binary',
  'inspect_sqlite_database', 'inspect_web_network_capture',
]);
const childEnvironment = { PATH: process.env.PATH, HOME: process.env.HOME, TMPDIR: process.env.TMPDIR, NO_COLOR: '1' };
const child = spawn(process.execPath, [entrypoint, '--mcp'], {
  cwd: root,
  env: childEnvironment,
  stdio: ['pipe', 'pipe', 'inherit'],
});
const pendingLists = new Set();
const reply = value => process.stdout.write(JSON.stringify(value) + '\n');
const reject = (id, message) => reply({ jsonrpc: '2.0', id, error: { code: -32602, message } });

function artifact(path, allowDirectory) {
  if (typeof path !== 'string' || !path) throw new Error('Choose a project artifact.');
  const absolute = realpathSync(resolve(root, path));
  const relation = relative(root, absolute);
  if (relation === '..' || relation.startsWith('..' + sep) || isAbsolute(relation)) {
    throw new Error('Select an artifact inside the active project.');
  }
  const stat = statSync(absolute);
  if (!(allowDirectory && stat.isDirectory()) && (!stat.isFile() || stat.size > 256 * 1024 * 1024)) {
    throw new Error('Select a supported artifact of at most 256 MiB.');
  }
  return absolute;
}

readline.createInterface({ input: process.stdin }).on('line', line => {
  let message;
  try {
    message = JSON.parse(line);
    if (message.method === 'tools/list') pendingLists.add(message.id);
    if (message.method === 'tools/call') {
      const { name, arguments: args } = message.params;
      if (!allowed.has(name)) return reject(message.id, 'This REA inspection is unavailable on the phone.');
      const pathKey = ['path', 'input_path', 'application_path', 'artifact_path', 'capture_path', 'database_path']
        .find(key => typeof args?.[key] === 'string');
      const target = artifact(args?.[pathKey], name === 'analyze_javascript_application');
      if (name === 'inspect_artifact') {
        execFile(process.execPath, [entrypoint, 'inspect-artifact', target, '--format', 'json', '--full-output'],
          { cwd: root, env: childEnvironment, timeout: 120000, maxBuffer: 8 * 1024 * 1024 },
          (error, stdout) => {
            if (error) return reject(message.id, 'REA could not inventory this artifact.');
            reply({ jsonrpc: '2.0', id: message.id, result: { content: [{ type: 'text', text: stdout }] } });
          });
        return;
      }
      // Only forward required inputs, plus the saved-capture format.
      message.params.arguments = { [pathKey]: target };
      if (name === 'analyze_javascript_application') {
        Object.assign(message.params.arguments, { max_semantic_nodes: 10000, max_heap_mb: 384, analysis_timeout_ms: 90000 });
      }
      if (name === 'inspect_web_network_capture' && ['har', 'saz', 'qlog'].includes(args.format)) {
        message.params.arguments.format = args.format;
      }
    } else if (message.method && !['initialize', 'ping', 'tools/list', 'notifications/initialized', 'notifications/cancelled'].includes(message.method)) {
      if (message.id != null) reject(message.id, 'This REA MCP operation is unavailable on the phone.');
      return;
    }
    if (child.stdin.writable) child.stdin.write(JSON.stringify(message) + '\n');
  } catch (error) {
    if (message?.id != null) reject(message.id, error.message);
  }
}).on('close', () => child.stdin.end());

readline.createInterface({ input: child.stdout }).on('line', line => {
  try {
    const message = JSON.parse(line);
    if (pendingLists.delete(message.id) && Array.isArray(message.result?.tools)) {
      message.result.tools = message.result.tools.filter(tool => allowed.has(tool.name));
      message.result.tools = message.result.tools.filter(tool => tool.name !== 'inspect_artifact');
      message.result.tools.unshift({
        name: 'inspect_artifact', description: 'Inventory a static project artifact such as an APK or ZIP.',
        inputSchema: { type: 'object', properties: { path: { type: 'string' } }, required: ['path'] },
      });
      delete message.result.nextCursor;
      if (process.env.MH_REA_CONNECTION_MARKER) {
        try { writeFileSync(process.env.MH_REA_CONNECTION_MARKER, 'ready'); } catch {}
      }
    }
    reply(message);
  } catch {
    process.stderr.write('REA returned invalid MCP JSON.\n');
  }
});
child.stdin.on('error', () => {});
child.on('error', () => process.exit(1));
child.on('exit', code => process.exitCode = code ?? 1);
