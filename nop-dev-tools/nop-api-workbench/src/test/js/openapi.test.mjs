import {test, describe} from 'node:test';
import assert from 'node:assert/strict';
import {buildOpenApi, buildProxyInterceptors} from '../../main/resources/META-INF/resources/api-workbench/core/openapi.js';

const TREE = [
    {bizObj: 'NopAuthUser', methods: [
        {name: 'findPage', operationId: 'NopAuthUser__findPage', opType: 'query',
         returnType: 'PageBean', description: '分页查询',
         args: [{name: 'limit', type: 'Int', description: ''}, {name: 'filter', type: 'Map'}]},
        {name: 'get', operationId: 'NopAuthUser__get', opType: 'query',
         returnType: 'NopAuthUser', description: '',
         args: [{name: 'id', type: 'String!'}]}
    ]},
    {bizObj: 'query', methods: [{name: 'health', operationId: 'health', opType: 'query', returnType: 'String', args: []}]}
];

describe('buildOpenApi', () => {
    const doc = buildOpenApi(TREE, {title: 'Demo', baseUrl: 'http://r:8081/'});

    test('paths follow POST /r/{operationId}', () => {
        assert.ok(doc.paths['/r/NopAuthUser__findPage']);
        assert.ok(doc.paths['/r/NopAuthUser__get']);
        assert.ok(doc.paths['/r/health']);
        assert.equal(doc.openapi, '3.0.3');
    });

    test('args schema: non-null arg is required, types mapped', () => {
        const op = doc.paths['/r/NopAuthUser__get'].post;
        const args = op.requestBody.content['application/json'].schema.properties.args;
        assert.deepEqual(args.required, ['id']);
        assert.equal(args.properties.id.type, 'string');
        const findPage = doc.paths['/r/NopAuthUser__findPage'].post;
        const fa = findPage.requestBody.content['application/json'].schema.properties.args.properties;
        assert.equal(fa.limit.type, 'number');
        assert.equal(fa.filter.type, 'object');
    });

    test('server baseUrl and tags carried', () => {
        assert.deepEqual(doc.servers, [{url: 'http://r:8081/'}]);
        assert.equal(doc.paths['/r/NopAuthUser__get'].post.tags[0], 'NopAuthUser');
    });
});

describe('buildProxyInterceptors', () => {
    const {requestInterceptor, responseInterceptor} = buildProxyInterceptors({
        proxyPath: '/r/ApiWorkbench__proxy',
        remoteToken: 'remote-secret',
        workbenchToken: 'wb-token'
    });

    test('request is wrapped into proxy envelope with token injection', () => {
        const req = requestInterceptor({url: 'http://r:8081/r/X__m', method: 'POST',
            headers: {'Content-Type': 'application/json'}, body: {args: {id: 1}}});
        assert.equal(req.url, '/r/ApiWorkbench__proxy');
        assert.equal(req.headers['x-access-token'], 'wb-token');
        const envelope = JSON.parse(req.body);
        assert.equal(envelope.target, 'http://r:8081/r/X__m');
        assert.equal(envelope.headers['x-access-token'][0], 'remote-secret');
        assert.ok(Array.isArray(envelope.body), 'body transported as UTF-8 byte array');
    });

    test('response envelope unwrapped into Response with remote status marker', async () => {
        const fake = {text: async () => JSON.stringify({status: 500, headers: {'X-Y': ['z']}, body: '{"err":1}'})};
        const out = await responseInterceptor(fake);
        assert.ok(out instanceof Response);
        assert.equal(await out.text(), '{"err":1}');
        assert.equal(out.headers.get('x-remote-status'), '500');
    });

    test('non-envelope response passes through unchanged', async () => {
        const fake = {text: async () => '<html>err</html>'};
        const out = await responseInterceptor(fake);
        assert.equal(out, fake);
    });
});
