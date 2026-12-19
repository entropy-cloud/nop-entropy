/**
 * 图工作台数据层测试（WI12 plan 2635 Phase 2）：node --test 运行，零 npm 依赖。
 *   node --test nop-code/nop-code-web/src/main/resources/META-INF/resources/graph/test/
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import {
  toElements, mergeElements, advanceCursor, applyGaps, traceHighlight,
  edgeKey, pageUrl, validatePage, ENDPOINTS, ROOT_PARTITION
} from '../lib/data.js';

const EDGE = (from, to, edgeType, resolved = true, extractorId = 'x1', deltaLayer = 'base') =>
  ({ fromPath: from, toPath: to, edgeType, deltaLayer, resolved, extractorId });

const PAGE = {
  moduleId: 'demo-mod',
  nextCursor: 'file:/demo/z.xml',
  nodes: [
    { nodeId: 'file:/demo/a.page.yaml', moduleId: 'demo-mod',
      outEdges: [EDGE('file:/demo/a.page.yaml', 'file:/demo/b.view.xml', 'INCLUDE')],
      inEdges: [EDGE('/pom.xml', 'file:/demo/a.page.yaml', 'MANUAL', true, 't')] },
    { nodeId: 'file:/demo/b.view.xml', moduleId: 'demo-mod',
      outEdges: [EDGE('file:/demo/b.view.xml', 'demoX', 'BIZ_REF', false, 'flux-view-edge-v1')],
      inEdges: [] },
    // 重复 nodeId（同节点多条边场景）：不得产出重复节点
    { nodeId: 'file:/demo/a.page.yaml', moduleId: 'demo-mod',
      outEdges: [EDGE('file:/demo/a.page.yaml', 'file:/demo/c.xbiz', 'BIZ_REF')], inEdges: [] }
  ]
};

test('toElements: 节点去重 + 出/入边都入图 + fragment 节点保真', () => {
  const els = toElements(PAGE);
  const nodes = els.filter(e => e.data.kind === 'node');
  const edges = els.filter(e => e.data.kind !== 'node');
  assert.equal(nodes.length, 5, '2 个声明节点 + 3 个合成端点节点（demoX、/pom.xml、c.xbiz）');
  // 3 条唯一边：a→b(INCLUDE)、pom→a(MANUAL)、b→demoX(BIZ_REF unresolved)、a→c
  assert.equal(edges.length, 4);
  const frag = nodes.find(n => n.data.id === 'file:/demo/b.view.xml');
  assert.ok(frag);
  // fragment/根路径归属：moduleId null -> (root)
  const pageRoot = { moduleId: ROOT_PARTITION, nodes: [{ nodeId: '/x', moduleId: null, outEdges: [], inEdges: [] }] };
  const elsRoot = toElements(pageRoot);
  assert.equal(elsRoot[0].data.moduleId, ROOT_PARTITION);
});

test('toElements: unresolved 边保留（诚实信封可见盲区）', () => {
  const els = toElements(PAGE);
  const unresolved = els.filter(e => e.data.kind !== 'node' && e.data.resolved === false);
  assert.equal(unresolved.length, 1);
  assert.equal(unresolved[0].data.target, 'demoX');
});

test('toElements: 边端点缺失时合成占位节点（fragment/跨分区目标）', () => {
  const els = toElements(PAGE);
  const ids = new Set(els.filter(e => e.data.kind === 'node').map(e => e.data.id));
  assert.ok(ids.has('demoX'), 'unresolved 目标 demoX 应有占位节点');
  assert.ok(ids.has('/pom.xml'));
  const synth = els.filter(e => e.data.kind === 'node' && e.data.synthetic === true);
  assert.ok(synth.every(n => ids.has(n.data.id)));
});

test('edgeKey: 确定性（deltaLayer/extractorId 参与区分；resolved 属样式不属键）', () => {
  assert.equal(edgeKey(EDGE('a', 'b', 'X')), edgeKey(EDGE('a', 'b', 'X')));
  assert.notEqual(edgeKey(EDGE('a', 'b', 'X')), edgeKey(EDGE('a', 'b', 'X', true, 'x2')));
});

test('mergeElements: 懒展开按键去重，仅返回新增', () => {
  const keys = new Set();
  const first = mergeElements(keys, PAGE);
  assert.equal(first.length, toElements(PAGE).length);
  const second = mergeElements(keys, PAGE);
  assert.deepEqual(second, [], '重复页不产生新增');
  const nextPage = {
    moduleId: 'demo-mod', nextCursor: null,
    nodes: [{ nodeId: 'file:/demo/z.xml', moduleId: 'demo-mod', outEdges: [], inEdges: [] }]
  };
  const fresh = mergeElements(keys, nextPage);
  assert.equal(fresh.length, 1);
});

test('advanceCursor: null/缺省 -> null（分区取完）', () => {
  assert.equal(advanceCursor(PAGE), 'file:/demo/z.xml');
  assert.equal(advanceCursor({ moduleId: 'm', nodes: [] }), null);
});

test('applyGaps: honest envelope 透传 + 契约校验', () => {
  const g = applyGaps({}, { summary: { unresolvedCount: 2, heuristicCount: 1, provenComplete: false } });
  assert.equal(g.unresolvedCount, 2);
  assert.equal(g.provenComplete, false);
  assert.throws(() => applyGaps({}, { summary: {} }), /provenComplete/);
});

test('traceHighlight: 首条路径节点/边集', () => {
  const hl = traceHighlight([{
    nodeIds: ['a', 'b'],
    hops: [{ from: 'a', to: 'b', edgeType: 'INCLUDE', deltaLayer: 'base', extractorId: 'x1' }]
  }]);
  assert.ok(hl.nodes.has('a') && hl.nodes.has('b'));
  assert.ok(hl.edges.has(edgeKey(EDGE('a', 'b', 'INCLUDE'))));
  assert.deepEqual(traceHighlight([]).nodes.size, 0);
  assert.throws(() => traceHighlight('x'), /array/i);
});

test('pageUrl: 参数名与后端 @Name 契约一致 + moduleId 必填', () => {
  const url = pageUrl('idx', 'demo-mod', null, 100);
  assert.ok(url.startsWith(ENDPOINTS.page));
  assert.ok(url.includes('indexId=idx') && url.includes('moduleId=demo-mod') && url.includes('limit=100'));
  assert.ok(!url.includes('cursor='));
  assert.ok(pageUrl('idx', 'm', 'cur', null).includes('cursor=cur'));
  assert.throws(() => pageUrl('idx', null), /moduleId/);
  assert.throws(() => pageUrl(null, 'm'), /indexId/);
});

test('validatePage: 契约缺字段显式抛错（无静默跳过）', () => {
  assert.throws(() => validatePage(null), /not an object/);
  assert.throws(() => validatePage({}), /nodes/);
  assert.throws(() => validatePage({ nodes: [{ outEdges: [] }] }), /nodeId/);
  assert.throws(() => validatePage({ nodes: [{ nodeId: 'x', outEdges: 'y' }] }), /outEdges/);
  assert.doesNotThrow(() => validatePage({ nodes: [{ nodeId: 'x' }] }));
});
