import {test, describe} from 'node:test';
import assert from 'node:assert/strict';
import {parseSdl} from '../../main/resources/META-INF/resources/api-workbench/core/sdl.js';

const SAMPLE = `
"""
Common paging result.
"""
type PageBean {
  items: [Any]
  total: Long
}

type Query {
  """Find one entity by id"""
  NopAuthUser__get(id: String = "x"): NopAuthUser
  findPage(
    "filter criteria"
    filter: Map
    limit: Int = 20
  ): PageBean
  health: String
}

type Mutation {
  NopAuthUser__save(data: NopAuthUser_Input!): Boolean
}

schema {
  query: Query
  mutation: Mutation
}

enum Status {
  ACTIVE
  DISABLED
}

input NopAuthUser_Input {
  name: String!
}

scalar Long
`;

describe('parseSdl', () => {
    const schema = parseSdl(SAMPLE);

    test('parses schema roots', () => {
        assert.equal(schema.roots.query, 'Query');
        assert.equal(schema.roots.mutation, 'Mutation');
    });

    test('parses type fields with descriptions', () => {
        const page = schema.getType('PageBean');
        assert.equal(page.description, 'Common paging result.');
        assert.equal(page.fields.length, 2);
        assert.equal(page.fields[0].name, 'items');
        assert.equal(page.fields[0].type, '[Any]');
    });

    test('parses field args with defaults and descriptions', () => {
        const query = schema.getType('Query');
        const findPage = query.fields.find(f => f.name === 'findPage');
        assert.ok(findPage);
        assert.equal(findPage.args[0].name, 'filter');
        assert.equal(findPage.args[0].description, 'filter criteria');
        assert.equal(findPage.args[1].name, 'limit');
        assert.equal(findPage.args[1].hasDefault, true);
        assert.equal(findPage.args[1].default, '20');
    });

    test('non-null argument type is captured', () => {
        const mutation = schema.getType('Mutation');
        const save = mutation.fields.find(f => f.name === 'NopAuthUser__save');
        assert.equal(save.args[0].type, 'NopAuthUser_Input!');
        assert.equal(save.type, 'Boolean');
    });

    test('enum values and scalars', () => {
        assert.deepEqual(schema.getType('Status').values.map(v => v.name), ['ACTIVE', 'DISABLED']);
        assert.ok(schema.scalars.has('Long'));
    });

    test('bizTree groups by BizObj__method convention', () => {
        const tree = schema.bizTree();
        const user = tree.find(g => g.bizObj === 'NopAuthUser');
        assert.ok(user);
        const names = user.methods.map(m => m.name).sort();
        assert.deepEqual(names, ['get', 'save']);
        const health = tree.find(g => g.bizObj === 'query');
        assert.ok(health.methods.find(m => m.name === 'health'));
    });

    test('defensive on malformed input', () => {
        assert.doesNotThrow(() => parseSdl('type Broken { field: '));
        assert.doesNotThrow(() => parseSdl(''));
        const empty = parseSdl('');
        assert.deepEqual(empty.bizTree(), []);
    });

    test('single-line descriptions attach to next definition', () => {
        const s = parseSdl('"the user" type User { name: String }');
        assert.equal(s.getType('User').description, 'the user');
    });
});
