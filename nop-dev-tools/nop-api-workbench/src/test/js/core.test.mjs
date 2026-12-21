import {test, describe} from 'node:test';
import assert from 'node:assert/strict';
import {Store} from '../../main/resources/META-INF/resources/api-workbench/core/store.js';
import {ConnectionStore, HistoryStore, detectRemote, normalizeBaseUrl} from '../../main/resources/META-INF/resources/api-workbench/core/connections.js';
import {EnvStore} from '../../main/resources/META-INF/resources/api-workbench/core/env.js';
import {executeGraphql, executeRest} from '../../main/resources/META-INF/resources/api-workbench/core/transport.js';

function memoryStorage() {
    const map = new Map();
    return {
        getItem: k => map.has(k) ? map.get(k) : null,
        setItem: (k, v) => map.set(k, String(v)),
        _map: map
    };
}

describe('Store', () => {
    test('persists and reloads namespaced state', () => {
        const storage = memoryStorage();
        const s1 = new Store('ns', 'k', {a: 1}, storage);
        s1.update({a: 2});
        const s2 = new Store('ns', 'k', {a: 1}, storage);
        assert.equal(s2.state.a, 2);
    });

    test('corrupted persistence falls back to defaults', () => {
        const storage = memoryStorage();
        storage.setItem('ns:k', '{not json');
        const s = new Store('ns', 'k', {a: 1}, storage);
        assert.equal(s.state.a, 1);
    });

    test('subscribe fires on update and unsubscribe stops it', () => {
        const s = new Store('ns2', 'k', {n: 0}, memoryStorage());
        let seen = 0;
        const off = s.subscribe(() => seen++);
        s.update({n: 1});
        off();
        s.update({n: 2});
        assert.equal(seen, 1);
    });
});

describe('ConnectionStore', () => {
    test('add/select/remove lifecycle', () => {
        const cs = new ConnectionStore('aw-t', memoryStorage());
        const id = cs.add({name: 'local', url: 'http://127.0.0.1:8080'});
        assert.equal(cs.current().id, id);
        cs.add({name: 'remote', url: 'https://remote.example.com', remote: true});
        const ids = cs.list().map(c => c.id);
        cs.select(ids[1]);
        assert.equal(cs.current().name, 'remote');
        cs.remove(ids[1]);
        assert.equal(cs.current().name, 'local');
    });

    test('export never leaks tokens', () => {
        const cs = new ConnectionStore('aw-t2', memoryStorage());
        cs.add({name: 'a', url: 'http://x', token: 'supersecret'});
        const exported = JSON.stringify(cs.exportSansSecrets());
        assert.ok(!exported.includes('supersecret'));
        assert.ok(exported.includes('<redacted>'));
    });
});

describe('HistoryStore', () => {
    test('scoped and capped per connection', () => {
        const hs = new HistoryStore('aw-t3', memoryStorage());
        for (let i = 0; i < 5; i++)
            hs.push('c1', {query: `q${i}`});
        hs.push('c2', {query: 'other'});
        assert.equal(hs.forConnection('c1').length, 5);
        assert.equal(hs.forConnection('c1')[0].query, 'q4');
        assert.equal(hs.forConnection('c2').length, 1);
    });
});

describe('EnvStore', () => {
    test('interpolates {{var}} and keeps unknown placeholders', () => {
        const es = new EnvStore('aw-t4', memoryStorage());
        es.setEnv('dev', {baseUrl: 'http://dev:8080', token: 't1'});
        es.select('dev');
        assert.equal(es.interpolate('{{baseUrl}}/graphql'), 'http://dev:8080/graphql');
        assert.equal(es.interpolate('{{nope}}'), '{{nope}}');
    });

    test('export masks secrets', () => {
        const es = new EnvStore('aw-t5', memoryStorage());
        es.setEnv('prod', {accessToken: 'secretvalue', plain: 'visible'});
        const exported = JSON.stringify(es.exportSansSecrets());
        assert.ok(!exported.includes('secretvalue'));
        assert.ok(exported.includes('visible'));
    });
});

describe('transport', () => {
    test('local graphql posts to connection /graphql with token header', async () => {
        let captured;
        const fetchImpl = async (url, init) => {
            captured = {url, init};
            return {
                status: 200,
                headers: {forEach(cb) {
                    cb('application/json', 'content-type');
                }},
                text: async () => '{"data":{"ok":1}}'
            };
        };
        const result = await executeGraphql(
            {url: 'http://127.0.0.1:8080/', token: 'tok'}, {query: '{ ok }'}, fetchImpl);
        assert.equal(captured.url, 'http://127.0.0.1:8080/graphql');
        assert.equal(captured.init.headers['x-access-token'], 'tok');
        assert.deepEqual(JSON.parse(captured.init.body).query, '{ ok }');
        assert.deepEqual(result.data.data, {ok: 1});
    });

    test('remote connection goes through the proxy with x-access-token injection', async () => {
        const calls = [];
        const fetchImpl = async (url, init) => {
            calls.push({url, init});
            if (url === '/r/ApiWorkbench__proxy') {
                return {
                    status: 200,
                    json: async () => ({
                        status: 200,
                        headers: {'Content-Type': ['application/json']},
                        body: '{"data":{"remote":true}}'
                    })
                };
            }
            throw new Error('remote connection must not fetch directly: ' + url);
        };
        const result = await executeRest(
            {url: 'https://remote.example.com', remote: true, token: 'remote-tok', workbenchToken: 'wb-tok'},
            {operationId: 'NopAuthUser__get', args: {id: '1'}}, fetchImpl);
        assert.equal(calls.length, 1);
        assert.equal(calls[0].url, '/r/ApiWorkbench__proxy');
        const envelope = JSON.parse(calls[0].init.body);
        assert.equal(envelope.target, 'https://remote.example.com/r/NopAuthUser__get');
        const forwardedHeaders = Object.fromEntries(
            Object.entries(envelope.headers).map(([k, v]) => [k, v[0]]));
        assert.equal(forwardedHeaders['x-access-token'], 'remote-tok');
        assert.equal(calls[0].init.headers['x-access-token'], 'wb-tok');
        assert.deepEqual(result.data.data, {remote: true});
    });

    test('env interpolation applies to connection base url', async () => {
        const env = new EnvStore('aw-t6', memoryStorage());
        env.setEnv('dev', {baseUrl: 'http://dev:9090'});
        env.select('dev');
        let captured;
        await executeGraphql({url: '{{baseUrl}}'}, {query: '{ ok }', env}, async (url, init) => {
            captured = url;
            return {status: 200, headers: {forEach() {
            }}, text: async () => '{}'};
        });
        assert.equal(captured, 'http://dev:9090/graphql');
    });
});

describe('connection helpers', () => {
    test('detectRemote', () => {
        assert.equal(detectRemote('http://127.0.0.1:8080'), false);
        assert.equal(detectRemote('http://localhost:8080'), false);
        assert.equal(detectRemote('http://10.1.2.3:8080'), true);
        assert.equal(detectRemote(''), true);
    });

    test('normalizeBaseUrl strips trailing slashes', () => {
        assert.equal(normalizeBaseUrl('http://x:8080///'), 'http://x:8080');
        assert.equal(normalizeBaseUrl('  http://x  '), 'http://x');
    });
});

describe('proxy body encoding', () => {
    test('multi-byte utf-8 content survives the proxy envelope', async () => {
        const calls = [];
        const fetchImpl = async (url, init) => {
            calls.push(init);
            return {
                status: 200,
                json: async () => ({status: 200, headers: {}, body: '{"ok":1}'})
            };
        };
        await executeRest(
            {url: 'https://remote.example.com', remote: true},
            {operationId: 'Demo__echo', args: {q: '中文查询', password: '密码123'}}, fetchImpl);
        const envelope = JSON.parse(calls[0].body);
        // envelope.body arrives as a JSON number array (Java byte[] transport):
        // decode UTF-8 to prove multi-byte content round-trips intact.
        const bytes = Uint8Array.from(envelope.body);
        const decoded = JSON.parse(new TextDecoder().decode(bytes));
        assert.ok(decoded.args.q.includes('中文'));
        assert.ok(decoded.args.password.includes('密码'));
    });
});

describe('EnvStore management', () => {
    test('deleteEnv removes and fixes current', () => {
        const es = new EnvStore('aw-t7', memoryStorage());
        es.setEnv('dev', {a: 1});
        es.setEnv('prod', {a: 2});
        es.select('dev');
        es.deleteEnv('dev');
        assert.equal(es.state.current, 'prod');
        assert.ok(!('dev' in es.state.envs));
        es.deleteEnv('prod');
        assert.equal(es.state.current, null);
    });

    test('setVar adds, updates and removes', () => {
        const es = new EnvStore('aw-t8', memoryStorage());
        es.setEnv('dev', {});
        es.setVar('dev', 'k1', 'v1');
        es.setVar('dev', 'k1', 'v2');
        assert.equal(es.currentVars().k1, 'v2');
        es.setVar('dev', 'k1', null);
        assert.ok(!('k1' in es.currentVars()));
    });
});
