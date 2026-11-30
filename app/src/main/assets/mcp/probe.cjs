const { spawn } = require('node:child_process');
const { readFileSync } = require('node:fs');
const readline = require('node:readline');

const MAX_RESPONSE = 512 * 1024;
const INITIAL_PROTOCOL = '2025-11-25';
const server = JSON.parse(readFileSync(process.argv[2], 'utf8'));
let nextId = 0;
let close = () => {};

function stdioClient() {
  const child = spawn(server.command, server.args ?? [], {
    cwd: server.cwd || process.cwd(),
    env: { ...process.env, ...server.env },
    shell: false,
    stdio: ['pipe', 'pipe', 'ignore'],
  });
  const pending = new Map();
  const stdout = readline.createInterface({ input: child.stdout });
  let size = 0;
  function fail(message) {
    for (const request of pending.values()) request.reject(new Error(message));
    pending.clear();
  }
  child.on('error', () => fail('The MCP command could not start.'));
  child.on('exit', () => fail('The MCP command exited before replying.'));
  child.stdin.on('error', () => fail('The MCP command closed its input.'));
  child.stdout.on('data', data => {
    size += data.length;
    if (size > MAX_RESPONSE) {
      fail('The MCP server returned too much output.');
      child.kill('SIGKILL');
    }
  });
  stdout.on('line', line => {
    try {
      const message = JSON.parse(line);
      const request = pending.get(message.id);
      if (request) {
        pending.delete(message.id);
        request.resolve(message);
      }
    } catch {
      fail('The MCP command returned invalid JSON.');
      child.kill('SIGKILL');
    }
  });
  close = () => {
    child.stdin.end();
    stdout.close();
    child.kill('SIGKILL');
  };
  return message => new Promise((resolve, reject) => {
    if (message.id !== undefined) pending.set(message.id, { resolve, reject });
    child.stdin.write(JSON.stringify(message) + '\n', err => {
      if (err) reject(new Error('The MCP command closed its input.'));
      else if (message.id === undefined) resolve(null);
    });
  });
}

function httpClient() {
  let session = null;
  let protocol = INITIAL_PROTOCOL;
  const controller = new AbortController();

  function headers() {
    const result = new Headers(server.headers ?? {});
    result.set('Accept', 'application/json, text/event-stream');
    result.set('Content-Type', 'application/json');
    if (session) result.set('Mcp-Session-Id', session);
    result.set('MCP-Protocol-Version', protocol);
    return result;
  }

  close = async () => {
    if (session && !controller.signal.aborted) {
      try {
        const response = await fetch(server.url ?? server.serverUrl, {
          method: 'DELETE', headers: headers(), redirect: 'error', signal: AbortSignal.timeout(1000),
        });
        await response.body?.cancel();
      } catch {}
    }
    controller.abort();
  };

  return async message => {
    const response = await fetch(server.url ?? server.serverUrl, {
      method: 'POST', headers: headers(), body: JSON.stringify(message),
      redirect: 'error', signal: controller.signal,
    });
    if (!response.ok) {
      await response.body?.cancel();
      throw new Error(response.status === 401 || response.status === 403
        ? 'The MCP server requires authentication.' : `The MCP server returned HTTP ${response.status}.`);
    }
    session = response.headers.get('mcp-session-id') || session;
    if (message.id === undefined) {
      await response.body?.cancel();
      return null;
    }
    const reply = await readReply(response, message.id);
    if (message.method === 'initialize' && typeof reply.result?.protocolVersion === 'string') {
      protocol = reply.result.protocolVersion;
    }
    return reply;
  };
}

async function readReply(response, id) {
  const sse = response.headers.get('content-type')?.includes('text/event-stream');
  const stream = response.body?.getReader();
  if (!stream) throw new Error('The MCP server did not reply.');
  const decoder = new TextDecoder();
  let buffer = '';
  let size = 0;
  try {
    while (true) {
      const { value, done } = await stream.read();
      if (done) break;
      size += value.byteLength;
      if (size > MAX_RESPONSE) throw new Error('The MCP server returned too much output.');
      buffer += decoder.decode(value, { stream: true });
      if (!sse) continue;
      let separator;
      while ((separator = /\r?\n\r?\n/.exec(buffer))) {
        const event = buffer.slice(0, separator.index);
        buffer = buffer.slice(separator.index + separator[0].length);
        const data = event.split(/\r?\n/).filter(line => line.startsWith('data:'))
          .map(line => line.slice(5).replace(/^ /, '')).join('\n');
        if (!data) continue;
        const message = JSON.parse(data);
        if (message.id === id) return message;
      }
    }
    if (!sse) {
      const message = JSON.parse(buffer + decoder.decode());
      if (message.id === id) return message;
    }
    throw new Error('The MCP server did not reply.');
  } finally {
    await stream.cancel().catch(() => {});
  }
}

async function probe() {
  const send = server.command ? stdioClient() : httpClient();
  async function call(method, params) {
    const message = await send({ jsonrpc: '2.0', id: ++nextId, method, params });
    if (!message || message.error || !message.result) throw new Error(`The MCP server rejected ${method}.`);
    return message.result;
  }
  const init = await call('initialize', {
    protocolVersion: INITIAL_PROTOCOL,
    capabilities: {},
    clientInfo: { name: 'Mobile Harness', version: '1' },
  });
  await send({ jsonrpc: '2.0', method: 'notifications/initialized' });
  const tools = [];
  let cursor;
  if (init.capabilities?.tools) {
    const cursors = new Set();
    do {
      const page = await call('tools/list', cursor ? { cursor } : {});
      if (!Array.isArray(page.tools)) throw new Error('The MCP server returned an invalid tool list.');
      for (const tool of page.tools) {
        if (typeof tool.name === 'string') tools.push(tool.name.slice(0, 120));
      }
      cursor = page.nextCursor;
      if (cursors.has(cursor)) break;
      cursors.add(cursor);
    } while (cursor && cursors.size < 8 && tools.length < 100);
  }
  return tools.slice(0, 100);
}

const timer = setTimeout(async () => {
  process.stdout.write(JSON.stringify({ error: 'The MCP connection timed out.' }) + '\n');
  await close();
  process.exit(1);
}, 12000);
probe().then(tools => {
  process.stdout.write(JSON.stringify({ tools }) + '\n');
}).catch(error => {
  const message = error instanceof SyntaxError || error instanceof TypeError
    ? 'Could not read the MCP server response.' : error.message;
  process.stdout.write(JSON.stringify({ error: message }) + '\n');
  process.exitCode = 1;
}).finally(async () => {
  clearTimeout(timer);
  await close();
});
