/**
 * Migration of packages/nop-web-e2e/tests/extension-demo.spec.ts to flux-test
 * (roadmap W4). IndexHtmlProvider extension injection contract: server-rendered
 * index.html anchors, manifest reachability, and the extension's builtin page.
 *
 * Requires: backend via scripts/e2e-server.sh web start (default port 8083 —
 * override BASE_URL).
 */
import { baseUrl, safeGoto, settle, BASE_URL, FtLike, login } from './_shared';

const EXTENSION_ID = 'example-extension-demo';
const EXTENSION_NAME = 'Harbor Operations Suite';
const EXTENSION_VERSION = '0.0.1';
const EXTENSION_BUILTIN_ROUTE = '/examples/extension-harbor';

interface ExtensionManifest {
  id: string;
  name: string;
  version?: string;
  entry: string;
  styleAssets?: string[];
  assets?: string[];
}

async function fetchIndexHtml(): Promise<string> {
  const resp = await fetch(baseUrl() + '/');
  if (!resp.ok) throw new Error(`GET / failed: ${resp.status}`);
  return resp.text();
}

export default async function extensionDemoSpec(ft: FtLike) {
  const steps: string[] = [];
  const stage = async (label: string, fn: () => Promise<void>) => {
    try {
      await fn();
      steps.push(label);
    } catch (e) {
      const msg = e instanceof Error ? e.message : String(e);
      throw new Error(`stage '${label}' failed (after: ${steps.join(' → ') || 'start'}): ${msg}`);
    }
  };

  // in-page fetch needs a same-origin document first
  await stage('settle', () => settle());
  await stage('goto-login', () => safeGoto(ft, baseUrl() + '/#/auth/login'));
  await stage('sleep', () => new Promise((r) => setTimeout(r, 3000)));
  // pre-auth before the shell's 401 reload fires: run 1 schedules reload and
  // returns; run 2 boots with a real token and proceeds
  let authed = true;
  await stage('login', async () => {
    authed = await login(ft);
  });
  if (!authed) return; // reload scheduled — the runner re-runs this spec
  await stage('fetch-html', async () => {
  // 1. 服务端 index.html 携带 data-nop-extension 锚点与扩展资源地址
  const html = await fetchIndexHtml();
  if (html.includes('<!--NOP_EXTENSIONS_INJECT-->')) {
    throw new Error('index.html still contains the extensions placeholder');
  }
  const scriptAnchor = `<script type="module" data-nop-extension data-nop-extension-id="${EXTENSION_ID}" src="/extensions/${EXTENSION_ID}/assets/index.js"></script>`;
  if (!html.includes(scriptAnchor)) {
    throw new Error('index.html missing extension script anchor');
  }
  const cssMatches = html.match(
    /<link rel="stylesheet" data-nop-extension data-nop-extension-id="[^"]+"[^>]*>/g,
  );
  if (!cssMatches || cssMatches.length === 0) {
    throw new Error('index.html missing extension stylesheet anchors');
  }
  for (const tag of cssMatches) {
    if (!tag.includes(`data-nop-extension-id="${EXTENSION_ID}"`)) {
      throw new Error('stylesheet anchor for unexpected extension: ' + tag);
    }
  }

  // 2. 扩展静态资源经 HTTP 可达（清单 + 入口 ESM）
  const manifestResp = await fetch(`/extensions/${EXTENSION_ID}/extension.json`);
  if (!manifestResp.ok) throw new Error(`extension.json unreachable: ${manifestResp.status}`);
  const manifest = (await manifestResp.json()) as ExtensionManifest;
  if (manifest.id !== EXTENSION_ID) throw new Error(`manifest id mismatch: ${manifest.id}`);
  if (manifest.name !== EXTENSION_NAME) throw new Error(`manifest name mismatch: ${manifest.name}`);
  if (manifest.version !== EXTENSION_VERSION) {
    throw new Error(`manifest version mismatch: ${manifest.version}`);
  }
  if (manifest.entry !== './assets/index.js') {
    throw new Error(`manifest entry mismatch: ${manifest.entry}`);
  }
  if (!manifest.styleAssets || manifest.styleAssets.length === 0) {
    throw new Error('manifest declares no styleAssets');
  }
  if (!manifest.assets || manifest.assets.length === 0) {
    throw new Error('manifest declares no assets');
  }
  const entryResp = await fetch(`/extensions/${EXTENSION_ID}/assets/index.js`);
  if (!entryResp.ok) throw new Error(`extension entry unreachable: ${entryResp.status}`);
  const entryBody = await entryResp.text();
  if (!entryBody.includes('export') || !entryBody.includes('default')) {
    throw new Error('extension entry is not an ESM library with default export');
  }
  });

  // 3. 宿主前端加载并应用扩展入口（内置页可用；扩展自带登录页，无需预登录）
  await stage('goto-builtin', () => safeGoto(ft, baseUrl() + '/#' + EXTENSION_BUILTIN_ROUTE));
  await stage('rendered', async () => {
    const rendered = await retryEvalTrue(
      ft,
      `(function(){
        const root=document.getElementById('root')||document.body;
        return (root.textContent||'').trim().length>0;
      })()`,
      15_000,
    );
    if (!rendered) throw new Error('builtin extension page did not render any content');
  });
}
