/**
 * 图工作台数据层测试（WI12 plan 2635 Phase 2）：node --test 运行，零 npm 依赖。
 *   node --test nop-code/nop-code-web/src/main/resources/META-INF/resources/graph/test/
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import {
  toElements, mergeElements, advanceCursor, applyGaps, traceHighlight,
  edgeKey, pageUrl, validatePage, ENDPOINTS, ROOT_PARTITION,
  moduleColorClass, MODULE_PALETTE, toDetail, toFocusElements,
  toDeltaMatrix, toImpactView, checkMaxHops, MAX_TRACE_HOPS, toGapBoard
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

test('moduleColorClass: 确定性哈希 + (root) 固定 class', () => {
  assert.equal(moduleColorClass('demo-mod'), moduleColorClass('demo-mod'));
  assert.equal(moduleColorClass(ROOT_PARTITION), 'mod-root');
  assert.ok(moduleColorClass('a').match(/^mod-\d$/));
  const classes = new Set(MODULE_PALETTE.map((_, i) => 'mod-' + i));
  assert.ok(classes.has(moduleColorClass('a')));
});

test('toDetail: 契约校验 + 字段/根符号分桶', () => {
  const d = toDetail({
    path: 'file:/x.xmeta',
    outEdges: [], inEdges: [],
    symbols: [
      { id: '1', kind: 'XDSL_META', name: 'meta', qualifiedName: 'meta', parentId: null },
      { id: '2', kind: 'FIELD', name: 'data', qualifiedName: 'meta.data', parentId: '1' },
      { id: '3', kind: 'ORM_FIELD', name: 'col', qualifiedName: 'e.col', parentId: '0' }
    ]
  });
  assert.equal(d.fields.length, 2);
  assert.equal(d.roots.length, 1);
  assert.equal(d.path, 'file:/x.xmeta');
  assert.throws(() => toDetail(null), /not an object/);
  assert.throws(() => toDetail({ path: 'p' }), /outEdges/);
  assert.throws(() => toDetail({ path: 'p', outEdges: [], inEdges: [] }), /symbols/);
  const empty = toDetail({ path: 'p', outEdges: [], inEdges: [], symbols: [] });
  assert.equal(empty.fields.length, 0);
});

test('toFocusElements: 首条路径聚焦子图 + 可选 hop 键', () => {
  const paths = [{
    nodeIds: ['a', 'b', 'c'],
    hops: [
      { from: 'a', to: 'b', edgeType: 'INCLUDE', weight: 2, deltaLayer: 'base', extractorId: 'e1' },
      { from: 'b', to: 'c', edgeType: 'BIZ_REF', weight: 1 }
    ],
    totalWeight: 3
  }];
  const focus = toFocusElements(paths);
  const nodes = focus.elements.filter(e => e.data.kind === 'node');
  const edges = focus.elements.filter(e => e.data.kind === 'edge');
  assert.equal(nodes.length, 3);
  assert.equal(edges.length, 2);
  assert.ok(nodes.every(n => n.data.traced === true));
  assert.equal(edges[1].data.deltaLayer, '(n/a)', '可选键缺省显示 (n/a) 不误报');
  assert.throws(() => toFocusElements('x'), /array/i);
  assert.equal(toFocusElements([]).elements.length, 0);
});

test('toDeltaMatrix: 行列模型 + 层并集升序 + 契约校验', () => {
  const m = toDeltaMatrix({
    total: 3,
    rows: [
      { basePath: '/b/child.xmeta', overrides: [
        { layer: 'L002', layerPriority: 2, fromPath: '/x', resolved: true },
        { layer: 'L001', layerPriority: 1, fromPath: '/y', resolved: false }] },
      { basePath: '/b/orphan.xmeta', overrides: [
        { layer: 'L001', layerPriority: 1, fromPath: '/z', resolved: false }] }
    ]
  });
  assert.deepEqual(m.layers, ['L001', 'L002']);
  assert.equal(m.rows.length, 2);
  assert.equal(m.rows[0].cells['L001'].resolved, false, 'unresolved 保留（诚实信封）');
  assert.equal(m.total, 3);
  assert.throws(() => toDeltaMatrix(null), /not an object/);
  assert.throws(() => toDeltaMatrix({ rows: 'x', total: 0 }), /rows/);
  assert.throws(() => toDeltaMatrix({ rows: [], total: 'x' }), /total/);
  assert.throws(() => toDeltaMatrix({ rows: [{ basePath: 1, overrides: [] }], total: 0 }), /basePath/);
  assert.throws(() => toDeltaMatrix({ rows: [{ basePath: 'b', overrides: [{}] }], total: 0 }), /layer/);
});

test('toImpactView: direction 校验 + depth 可选键 + 语义文案', () => {
  const v = toImpactView({
    impactedNodes: [{ nodeId: 'a', depth: 1 }, { nodeId: 'b' }],
    riskLevel: 'HIGH'
  }, 'down');
  assert.equal(v.nodes.length, 2);
  assert.equal(v.nodes[1].depth, null, '非 ImpactedNode 回退分支无 depth 为合法');
  assert.ok(v.semantics.includes('被影响者'));
  assert.equal(v.riskLevel, 'HIGH');
  assert.throws(() => toImpactView({ impactedNodes: [] }, 'sideways'), /up\|down/);
  assert.throws(() => toImpactView(null, 'up'), /impactedNodes/);
  assert.throws(() => toImpactView({ impactedNodes: [{}] }, 'up'), /nodeId/);
});

test('checkMaxHops: 前端镜像 fail-fast', () => {
  assert.doesNotThrow(() => checkMaxHops(null));
  assert.doesNotThrow(() => checkMaxHops(MAX_TRACE_HOPS));
  assert.throws(() => checkMaxHops(MAX_TRACE_HOPS + 1), /hard cap/);
  assert.throws(() => checkMaxHops(0), /hard cap/);
});

test('toGapBoard: honest envelope + 列不对称契约', () => {
  const b = toGapBoard({
    unresolvedEdges: [{ fromPath: 'a', toPath: 'demoX', edgeType: 'BIZ_REF', extractorId: 'e1', deltaLayer: 'base' }],
    heuristicEdges: [{ fromPath: 'c', toPath: 'd', extractorId: 'expr-ref-v1' }],
    summary: { unresolvedCount: 1, heuristicCount: 1, provenComplete: false }
  });
  assert.equal(b.unresolved.length, 1);
  assert.equal(b.heuristic.length, 1);
  assert.equal(b.heuristic[0].extractorId, 'expr-ref-v1');
  assert.equal(b.summary.provenComplete, false);
  // provenComplete=true 违反诚实信封 → 显式抛错
  assert.throws(() => toGapBoard({
    unresolvedEdges: [], heuristicEdges: [],
    summary: { unresolvedCount: 0, heuristicCount: 0, provenComplete: true }
  }), /honest envelope/);
  assert.throws(() => toGapBoard({ summary: { provenComplete: false } }), /unresolvedEdges/);
  assert.throws(() => toGapBoard({
    unresolvedEdges: [{ fromPath: 'a' }], heuristicEdges: [],
    summary: { unresolvedCount: 1, heuristicCount: 0, provenComplete: false }
  }), /toPath/);
});
