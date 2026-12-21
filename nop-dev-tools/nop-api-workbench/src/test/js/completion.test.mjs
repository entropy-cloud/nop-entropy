import {test, describe} from 'node:test';
import assert from 'node:assert/strict';
import {parseSdl} from '../../main/resources/META-INF/resources/api-workbench/core/sdl.js';
import {suggestCompletions, autoExpandSelection} from '../../main/resources/META-INF/resources/api-workbench/core/completion.js';

const SDL = `
type NopAuthUser { id: String name: String dept: NopAuthDept }
type NopAuthDept { id: String name: String }
type PageBean { items: [NopAuthUser] total: Long }
type Query {
  NopAuthUser__findPage(filter: Map, limit: Int): PageBean
  NopAuthUser__get(id: String): NopAuthUser
  health: String
}
schema { query: Query }
`;

const schema = parseSdl(SDL);

describe('suggestCompletions', () => {
    test('root operation suggests root fields', () => {
        const text = 'query { ';
        const list = suggestCompletions(schema, text, text.length);
        const labels = list.map(s => s.label);
        assert.ok(labels.includes('NopAuthUser__findPage'));
        assert.ok(labels.includes('health'));
    });

    test('root prefix filters', () => {
        const text = 'query { NopAuthUser__g';
        const list = suggestCompletions(schema, text, text.length);
        assert.deepEqual(list.map(s => s.label), ['NopAuthUser__get']);
    });

    test('selection suggests sibling fields of nested type', () => {
        const text = 'query { NopAuthUser__get(id: "1") { ';
        const list = suggestCompletions(schema, text, text.length);
        const labels = list.map(s => s.label);
        assert.deepEqual(labels, ['id', 'name', 'dept']);
    });

    test('selection on PageBean suggests items/total', () => {
        const text = 'query { NopAuthUser__findPage { ';
        const list = suggestCompletions(schema, text, text.length);
        assert.deepEqual(list.map(s => s.label), ['items', 'total']);
    });
});

describe('autoExpandSelection', () => {
    test('scalar leaf is not expanded', () => {
        const out = autoExpandSelection(schema, 'query', 'health');
        assert.equal(out, 'health');
    });

    test('non-scalar leaf expands one level with scalar leaves', () => {
        const out = autoExpandSelection(schema, 'query', 'NopAuthUser__get', 'id: "1"');
        assert.ok(out.startsWith('NopAuthUser__get(id: "1") {'));
        assert.ok(out.includes('id'));
        assert.ok(out.includes('name'));
        // dept is non-scalar: expanded one level deep
        assert.ok(out.includes('dept {'));
    });
});
