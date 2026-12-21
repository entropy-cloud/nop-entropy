import {test, describe} from 'node:test';
import assert from 'node:assert/strict';
import {argControlType, buildArgsJson, buildCurl} from '../../main/resources/META-INF/resources/api-workbench/core/rest-args.js';

describe('argControlType', () => {
    test('maps type strings to controls', () => {
        assert.equal(argControlType('Int'), 'number');
        assert.equal(argControlType('Long!'), 'number');
        assert.equal(argControlType('Boolean'), 'boolean');
        assert.equal(argControlType('Map'), 'json');
        assert.equal(argControlType('NopAuthUser_Input'), 'json');
        assert.equal(argControlType('[String]'), 'text');
        assert.equal(argControlType('String'), 'text');
        assert.equal(argControlType(null), 'text');
    });
});

describe('buildArgsJson', () => {
    const defs = [
        {name: 'id', type: 'String'},
        {name: 'limit', type: 'Int'},
        {name: 'enabled', type: 'Boolean'},
        {name: 'filter', type: 'Map'}
    ];

    test('coerces numbers, booleans and json', () => {
        const out = buildArgsJson(defs, {
            id: 'u1',
            limit: '20',
            enabled: 'true',
            filter: '{"name": "x"}'
        });
        assert.deepEqual(out, {id: 'u1', limit: 20, enabled: true, filter: {name: 'x'}});
    });

    test('empty values are omitted', () => {
        assert.deepEqual(buildArgsJson(defs, {id: '', limit: null}), {});
    });

    test('invalid json reports the offending arg', () => {
        try {
            buildArgsJson(defs, {filter: '{oops'});
            assert.fail('should throw');
        } catch (e) {
            assert.equal(e.argName, 'filter');
            assert.ok(e.message.includes('filter'));
        }
    });

    test('unknown number string stays verbatim', () => {
        assert.deepEqual(buildArgsJson([{name: 'limit', type: 'Int'}], {limit: 'abc'}), {limit: 'abc'});
    });
});

describe('buildCurl', () => {
    test('echoes url/body and masks the token', () => {
        const curl = buildCurl('http://127.0.0.1:8080/r/Demo__get', 'secret-token', '{"args":{"id":"1"}}');
        assert.ok(curl.includes("curl -X POST 'http://127.0.0.1:8080/r/Demo__get'"));
        assert.ok(curl.includes("-d '{\"args\":{\"id\":\"1\"}}'"));
        assert.ok(!curl.includes('secret-token'));
        assert.ok(curl.includes('<redacted>'));
    });

    test('escapes single quotes in body', () => {
        const body = JSON.stringify({args: {q: "o'brien"}});
        const curl = buildCurl('http://x/r/A', null, body);
        assert.ok(curl.includes("'\\''"));
    });
});
