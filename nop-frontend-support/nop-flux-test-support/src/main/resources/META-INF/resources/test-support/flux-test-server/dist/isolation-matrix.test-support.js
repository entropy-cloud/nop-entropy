import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import path from 'node:path';
const FIXTURE_HTML = `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <title>Flux Isolation Matrix Fixture</title>
  <script>
    window.__NOP_DEBUGGER_API__ = {
      controllerId: 'iso-fixture',
      sessionId: 'iso-sess',
      queryEvents: () => [],
      getLatestErrors: () => [],
      getStabilityState: () => ({ stable: true }),
    };
    window.__touchEvents = 0;
  </script>
</head>
<body>
  <main>
    <h1>Isolation Fixture</h1>
    <button id="touch-target" type="button" style="width:120px;height:60px;">Tap</button>
    <label for="file-input">Upload</label>
    <input id="file-input" type="file" />
    <a id="download-link" href="/download?name=default.txt&body=default" download="default.txt">Download</a>
  </main>
  <script>
    document.getElementById('touch-target').addEventListener('touchstart', () => {
      window.__touchEvents += 1;
    });
  </script>
</body>
</html>`;
/**
 * Self-contained loopback HTTP fixture server for real-Chrome T1–T6 isolation tests.
 * Provides:
 * - `/` HTML fixture with minimal `__NOP_DEBUGGER_API__` stub (instant attach)
 * - `/barrier?group=<id>&count=<n>` deterministic concurrency rendezvous
 * - `/api/echo` echoes query + `x-spec-token` header as JSON
 * - `/download?name=<file>&body=<text>` attachment download endpoint
 * - `/now` authoritative wall-clock epoch ms from Node (unaffected by page clock shim)
 */
export async function startIsolationFixtureServer() {
    const barriers = new Map();
    const server = createServer((req, res) => {
        const url = new URL(req.url ?? '/', 'http://127.0.0.1');
        if (url.pathname === '/barrier') {
            const group = url.searchParams.get('group') ?? 'default';
            const count = Math.max(1, Number(url.searchParams.get('count') ?? '2'));
            const list = barriers.get(group) ?? [];
            barriers.set(group, list);
            list.push(() => {
                res.writeHead(200, {
                    'content-type': 'application/json',
                    'cache-control': 'no-store',
                });
                res.end(JSON.stringify({ ok: true, group, count }));
            });
            if (list.length >= count) {
                barriers.delete(group);
                for (const release of list)
                    release();
            }
            return;
        }
        if (url.pathname === '/api/echo') {
            res.writeHead(200, {
                'content-type': 'application/json',
                'cache-control': 'no-store',
            });
            res.end(JSON.stringify({
                token: req.headers['x-spec-token'] ?? null,
                tag: url.searchParams.get('tag'),
            }));
            return;
        }
        if (url.pathname === '/download') {
            const name = path.basename(url.searchParams.get('name') ?? 'file.txt');
            const body = url.searchParams.get('body') ?? 'empty';
            res.writeHead(200, {
                'content-type': 'application/octet-stream',
                'content-disposition': `attachment; filename="${name}"`,
                'cache-control': 'no-store',
            });
            res.end(body);
            return;
        }
        if (url.pathname === '/now') {
            res.writeHead(200, {
                'content-type': 'application/json',
                'cache-control': 'no-store',
            });
            res.end(JSON.stringify({ now: Date.now() }));
            return;
        }
        res.writeHead(200, {
            'content-type': 'text/html; charset=utf-8',
            'cache-control': 'no-store',
        });
        res.end(FIXTURE_HTML);
    });
    await new Promise((resolve) => server.listen(0, '127.0.0.1', () => resolve()));
    const port = server.address().port;
    return {
        port,
        baseUrl: `http://127.0.0.1:${port}/`,
        resetBarriers() {
            for (const list of barriers.values()) {
                for (const release of list)
                    release();
            }
            barriers.clear();
        },
        close() {
            for (const list of barriers.values()) {
                for (const release of list)
                    release();
            }
            barriers.clear();
            return new Promise((resolve) => server.close(() => resolve()));
        },
    };
}
export function createTempSpecHarness() {
    const dirs = [];
    return {
        writeSpec(name, body) {
            const dir = mkdtempSync(path.join(tmpdir(), 'flux-p4-iso-spec-'));
            dirs.push(dir);
            const file = path.join(dir, name);
            writeFileSync(file, body, 'utf8');
            return file;
        },
        createRunsDir() {
            const dir = mkdtempSync(path.join(tmpdir(), 'flux-p4-iso-runs-'));
            dirs.push(dir);
            return dir;
        },
        cleanup() {
            for (const dir of dirs.splice(0))
                rmSync(dir, { recursive: true, force: true });
        },
    };
}
