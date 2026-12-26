#!/usr/bin/env node
// E-1 capture proxy (plan 2670 WI2 Phase B) — node http pipe edition.
// Transparent proxy: records request/response bodies, forwards verbatim
// (streaming-safe pipe) to the upstream llama-server.
// Usage: node capture_proxy.mjs --listen 127.0.0.1:8094 --upstream 8093 --capture-dir <dir>
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import timeist from 'node:util'; // eslint-disable-line

const args = process.argv.slice(2);
function argOf(name, dflt) {
  const i = args.indexOf(name);
  return i >= 0 ? args[i + 1] : dflt;
}
const listenPort = Number(argOf('--listen', '127.0.0.1:8094').split(':')[1]);
const upstreamPort = Number(argOf('--upstream', '8093'));
const captureDir = path.resolve(argOf('--capture-dir', '.'));
fs.mkdirSync(captureDir, { recursive: true });

let seq = 0;
function redactHeaders(h) {
  const out = {};
  for (const [k, v] of Object.entries(h)) {
    out[k] = /authorization|x-api-key/i.test(k) ? String(v).slice(0, 12) + '...REDACTED' : v;
  }
  return out;
}

const server = http.createServer((creq, cres) => {
  const chunks = [];
  creq.on('data', (c) => chunks.push(c));
  creq.on('end', () => {
    const body = Buffer.concat(chunks);
    const n = String(++seq).padStart(3, '0');
    let streamReq = /"stream"\s*:\s*true/.test(body.toString('latin1'));
    let forwarded = body;
    const overrides = {};
    try {
      const obj = JSON.parse(body.toString('utf8'));
      if (obj && obj.reasoning_effort === 'max') {
        obj.reasoning_effort = 'xhigh';
        forwarded = Buffer.from(JSON.stringify(obj), 'utf8');
        overrides.reasoning_effort = 'max -> xhigh';
      }
    } catch { /* not JSON: forward verbatim */ }
    const meta = {
      seq: n,
      method: creq.method,
      path: creq.url,
      request_headers: redactHeaders(creq.headers),
      stream_requested: streamReq,
      forward_overrides: overrides,
      captured_at: new Date().toISOString(),
    };
    fs.writeFileSync(path.join(captureDir, `${n}-request.json`), body);
    if (forwarded !== body) fs.writeFileSync(path.join(captureDir, `${n}-forwarded-request.json`), forwarded);
    fs.writeFileSync(path.join(captureDir, `${n}-meta.json`), JSON.stringify(meta, null, 1));

    const upReq = http.request(
      { host: '127.0.0.1', port: upstreamPort, method: creq.method, path: creq.url,
        headers: { ...creq.headers, host: `127.0.0.1:${upstreamPort}`,
          // forwarded body may differ (recorded normalization) -> let node set length
          'content-length': forwarded.length } },
      (upRes) => {
        const fh = fs.createWriteStream(path.join(captureDir, `${n}-response.bin`));
        cres.writeHead(upRes.statusCode || 502, upRes.headers);
        upRes.on('data', (c) => fh.write(c));
        upRes.pipe(cres);
        upRes.on('end', () => fh.end());
        upRes.on('error', (e) => {
          fh.end();
          fs.appendFileSync(path.join(captureDir, 'PROXY_ERRORS.log'),
            `${n}: upstream error ${e.message}\n`);
          try { cres.destroy(e); } catch { /* already gone */ }
        });
      });
    upReq.on('error', (e) => {
      fs.appendFileSync(path.join(captureDir, 'PROXY_ERRORS.log'),
        `${n}: connect error ${e.message}\n`);
      if (!cres.headersSent) {
        cres.writeHead(502, { 'content-type': 'application/json' });
        cres.end(JSON.stringify({ error: { message: `capture proxy upstream failure: ${e.message}` } }));
      } else cres.destroy();
    });
    upReq.end(forwarded);
  });
});

server.listen(listenPort, '127.0.0.1', () => {
  console.log(`capture proxy listening on 127.0.0.1:${listenPort} -> 127.0.0.1:${upstreamPort}, dir=${captureDir}`);
});
