import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { createReadStream } from 'node:fs';
import { homedir } from 'node:os';
import { resolve, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { validateState } from './public/model.js';

const directory = dirname(fileURLToPath(import.meta.url));
const assets = new Map([
  ['/', ['index.html', 'text/html; charset=utf-8']],
  ['/app.js', ['app.js', 'text/javascript; charset=utf-8']],
  ['/model.js', ['model.js', 'text/javascript; charset=utf-8']],
  ['/history.js', ['history.js', 'text/javascript; charset=utf-8']],
  ['/styles.css', ['styles.css', 'text/css; charset=utf-8']],
  ['/icon.svg', ['icon.svg', 'image/svg+xml']],
  ['/icon-192.png', ['icon-192.png', 'image/png']],
  ['/icon-512.png', ['icon-512.png', 'image/png']],
  ['/manifest.webmanifest', ['manifest.webmanifest', 'application/manifest+json']]
]);

export function dashboardServer({ stateFile = process.env.LATENCY_STATE_FILE || resolve(homedir(), 'memory/latency_ea4186/files/latency/state.json') } = {}) {
  return createServer(async (request, response) => {
    response.setHeader('Cache-Control', 'no-store');
    response.setHeader('X-Content-Type-Options', 'nosniff');
    response.setHeader('Referrer-Policy', 'no-referrer');
    response.setHeader('Content-Security-Policy', "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; object-src 'none'; base-uri 'none'; form-action 'none'");
    if (!['GET', 'HEAD'].includes(request.method)) {
      response.writeHead(405, { Allow: 'GET, HEAD' });
      response.end();
      return;
    }
    let pathname;
    try {
      pathname = new URL(request.url, 'http://dashboard').pathname;
    } catch {
      response.writeHead(400);
      response.end('Invalid request URL');
      return;
    }
    try {
      if (pathname === '/api/state') {
        const chunks = [];
        let size = 0;
        for await (const chunk of createReadStream(stateFile)) {
          size += chunk.length;
          if (size > 5 * 1024 * 1024) throw new Error('State exceeds 5 MiB');
          chunks.push(chunk);
        }
        const state = JSON.parse(Buffer.concat(chunks).toString('utf8'));
        validateState(state);
        response.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
        response.end(request.method === 'HEAD' ? undefined : JSON.stringify({ state, read_at: new Date().toISOString() }));
        return;
      }
      const asset = assets.get(pathname);
      if (!asset) {
        response.writeHead(404);
        response.end('Not found');
        return;
      }
      const content = await readFile(resolve(directory, 'public', asset[0]));
      response.writeHead(200, { 'Content-Type': asset[1] });
      response.end(request.method === 'HEAD' ? undefined : content);
    } catch (error) {
      response.writeHead(503, { 'Content-Type': 'application/json; charset=utf-8' });
      const message = error.code === 'ENOENT'
        ? 'Waiting for the shared latency data file. No measurements are available yet.'
        : 'The latest data could not be read. Check that the state file is valid schema version 1 JSON.';
      response.end(request.method === 'HEAD' ? undefined : JSON.stringify({ error: message }));
    }
  });
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT || 3100);
  dashboardServer().listen(port, '0.0.0.0', () => console.log(`Latency dashboard listening on ${port}`));
}
