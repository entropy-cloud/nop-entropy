import { Fragment as _Fragment, jsx as _jsx, jsxs as _jsxs } from "react/jsx-runtime";
import { useCallback, useEffect, useRef, useState } from 'react';
import { Badge, Button, ScrollArea } from '@nop-chaos/ui';
import { EmptyState } from './empty-state.js';
function axName(name) {
    if (typeof name === 'string')
        return name || undefined;
    if (name && typeof name === 'object' && typeof name.value === 'string' && name.value)
        return name.value;
    return undefined;
}
const DEGRADE_NO_SNAPSHOTS = '该 spec 无 DOM 快照（未开 --capture-dom-snapshots，或采样锚未命中）——回放页签如实缺席，不虚构';
const DEGRADE_FETCH = 'DOM 快照加载失败（file:// 直开时 iframe 受限——请经 console 服务或 http 打开报告）';
const FILE_VIEW_NOTE = '快照为 MHTML（同源沙箱渲染）；外链资源按 Content-Location 绝对 URL 加载，file:// 场景如实降级';
const HOVER_CLASS = 'flux-wt9-replay-hover';
function overlayCss(doc) {
    if (doc.getElementById('flux-wt9-replay-style'))
        return;
    const style = doc.createElement('style');
    style.id = 'flux-wt9-replay-style';
    style.textContent = [
        `.${HOVER_CLASS} { outline: 2px solid #f59e0b !important; outline-offset: -2px; }`,
        'html, body { overscroll-behavior: contain; }',
        '::-webkit-scrollbar { width: 10px; height: 10px; }',
        '::-webkit-scrollbar-track, ::-webkit-scrollbar-corner { background: transparent; }',
        '::-webkit-scrollbar-thumb { background-color: rgba(72, 86, 106, 0.25); border-radius: 9999px; border: 1px solid transparent; background-clip: content-box; min-height: 32px; min-width: 32px; }',
        '::-webkit-scrollbar-thumb:hover { background-color: rgba(72, 86, 106, 0.45); }',
        '::-webkit-scrollbar-thumb:active { background-color: rgba(72, 86, 106, 0.6); }',
    ].join('\n');
    doc.head?.appendChild(style);
}
function ensureOverlayMarker(doc) {
    overlayCss(doc);
    let marker = doc.querySelector('[data-flux-replay-overlay]');
    if (!marker && doc.body) {
        marker = doc.createElement('div');
        marker.setAttribute('data-flux-replay-overlay', '');
        doc.body.appendChild(marker);
    }
    return marker;
}
function applyHover(doc, target) {
    doc.querySelectorAll(`.${HOVER_CLASS}`).forEach((el) => el.classList.remove(HOVER_CLASS));
    if (target) {
        target.classList.add(HOVER_CLASS);
        const marker = ensureOverlayMarker(doc);
        if (marker)
            marker.setAttribute('data-flux-replay-overlay-target', target.tagName.toLowerCase());
    }
}
/** One replay pane: explicit allow-same-origin sandbox only (no allow-scripts
 * — snapshot content never executes; all inspection runs from the parent). */
/** Resource resolution Decision (viewer side): Chrome renders MHTML only as a
 * top-level document, so the panel reconstructs the archived text/html part
 * (quoted-printable decoded) and renders it in a same-origin sandboxed srcdoc
 * iframe. External assets keep their absolute Content-Location URLs — resolvable
 * when the app origin is reachable; offline/file:// degrades with the honest note. */
export function parseMhtmlSnapshot(mhtml) {
    // real Blink MHTML folds the Content-Type header across lines (type=...,
    // boundary=... on continuation lines) — match lazily across them
    const contentType = /Content-Type:\s*multipart\/related;[\s\S]{0,200}?boundary="?([^"\r\n;]+)"?/i.exec(mhtml);
    if (!contentType)
        return null;
    const boundary = `--${contentType[1].trim()}`;
    for (const rawPart of mhtml.split(boundary)) {
        if (rawPart.includes('Content-Type: text/html') || rawPart.includes('Content-Type: text/html')) {
            const splitAt = rawPart.search(/\r?\n\r?\n/);
            if (splitAt < 0)
                continue;
            const headers = rawPart.slice(0, splitAt);
            const body = rawPart.slice(splitAt).replace(/^\r?\n\r?\n/, '');
            if (!/quoted-printable/i.test(headers))
                return body.replace(/=\r?\n/g, '');
            const decoded = body
                .replace(/=\r?\n/g, '')
                .replace(/=([0-9A-F]{2})/g, (_, hex) => String.fromCharCode(parseInt(hex, 16)));
            return decoded;
        }
    }
    return null;
}
function SnapshotPane({ snapshot, side, mainRef, onInspect, onFrameLoad }) {
    return (_jsxs("div", { className: "min-w-0 flex-1 space-y-1", "data-testid": side ? `dom-replay-${side}` : 'dom-replay-frame-pane', children: [side ? (_jsxs("p", { className: "text-xs font-medium", children: [side === 'before' ? 'Before' : 'After', " \u00B7 \u951A #", snapshot.seq] })) : null, _jsx(SnapshotBody, { snapshot: snapshot, side: side, mainRef: side ? undefined : mainRef, onInspect: side ? undefined : onInspect, onFrameLoad: side ? undefined : onFrameLoad }, snapshot.html)] }));
}
function SnapshotBody({ snapshot, side, mainRef, onInspect, onFrameLoad }) {
    const [body, setBody] = useState(null);
    const [failed, setFailed] = useState(false);
    useEffect(() => {
        let alive = true;
        fetch(`artifacts/${snapshot.html}`)
            .then((res) => (res.ok ? res.text() : Promise.reject(new Error(`HTTP ${res.status}`))))
            .then((text) => {
            const html = parseMhtmlSnapshot(text);
            if (!alive)
                return;
            if (html === null)
                setFailed(true);
            else
                setBody(html);
        })
            .catch(() => {
            if (alive)
                setFailed(true);
        });
        return () => {
            alive = false;
        };
    }, [snapshot.html]);
    if (failed) {
        return (_jsx("div", { className: "h-72 w-full rounded border p-3 text-xs text-muted-foreground", "data-testid": "dom-replay-fetch-failed", children: DEGRADE_FETCH }));
    }
    return (_jsx(_Fragment, { children: body !== null ? (_jsx("iframe", { ref: mainRef, "data-testid": side ? `dom-replay-${side}-frame` : 'dom-replay-frame', sandbox: "allow-same-origin", srcDoc: body, className: "h-72 w-full rounded border bg-white", title: `DOM snapshot ${snapshot.html}`, onLoad: (event) => {
                onFrameLoad?.();
                const doc = event.target.contentDocument;
                if (!doc)
                    return;
                overlayCss(doc);
                if (!onInspect)
                    return;
                // parent-injected same-origin listeners: raw pointer events fire in the
                // frame's document; the parent synthesizes inspection from them
                doc.addEventListener('mousemove', (e) => onInspect(e.clientX, e.clientY, 'move', true));
                doc.addEventListener('click', (e) => onInspect(e.clientX, e.clientY, 'click', true));
            } })) : (_jsx("div", { className: "h-72 w-full rounded border p-3 text-xs text-muted-foreground", "data-testid": "dom-replay-loading", children: DEGRADE_FETCH })) }));
}
function AxTreePanel({ snapshot }) {
    return _jsx(AxTreeBody, { snapshot: snapshot }, snapshot.ax);
}
function AxTreeBody({ snapshot }) {
    const [nodes, setNodes] = useState(null);
    const [failed, setFailed] = useState(false);
    useEffect(() => {
        let alive = true;
        fetch(`artifacts/${snapshot.ax}`)
            .then((res) => (res.ok ? res.json() : Promise.reject(new Error(`HTTP ${res.status}`))))
            .then((parsed) => {
            if (!alive)
                return;
            setNodes(Array.isArray(parsed) ? parsed : []);
        })
            .catch(() => {
            if (alive)
                setFailed(true);
        });
        return () => {
            alive = false;
        };
    }, [snapshot.ax]);
    if (failed)
        return _jsx("p", { className: "text-xs text-muted-foreground", "data-testid": "ax-absent", children: DEGRADE_FETCH });
    if (nodes === null)
        return _jsx("p", { className: "text-xs text-muted-foreground", children: "AXTree \u52A0\u8F7D\u4E2D\u2026" });
    const focused = nodes.find((node) => node.focused === true);
    return (_jsxs("div", { "data-testid": "ax-panel", children: [_jsxs("div", { className: "mb-1 flex items-center gap-2 flex-wrap", children: [_jsxs(Badge, { variant: "outline", children: ["AXTree ", nodes.length, " \u8282\u70B9"] }), focused ? (_jsxs(Badge, { variant: "secondary", "data-testid": "ax-focused", children: ["focused: ", axName(focused.role) ?? 'node', axName(focused.name) ? ` — ${axName(focused.name)}` : ''] })) : (_jsx("span", { className: "text-muted-foreground", "data-testid": "ax-focused-absent", children: "\u5FEB\u7167\u951A\u65E0 focused \u8282\u70B9\uFF08\u5982\u5B9E\uFF09" }))] }), _jsx(ScrollArea, { className: "max-h-40 rounded border", "data-testid": "ax-tree-scroll", children: _jsx("ul", { className: "space-y-0.5 p-2 pr-5 text-xs font-mono", children: nodes.slice(0, 100).map((node, index) => (_jsxs("li", { "data-testid": "ax-node", "data-focused": node.focused ? 'true' : undefined, children: [axName(node.role) ?? 'node', axName(node.name) ? ` "${axName(node.name)}"` : '', node.focused ? ' ← focused' : ''] }, node.nodeId ?? index))) }) })] }));
}
export function DomReplayPanel({ spec }) {
    const snapshots = spec.trace?.domSnapshots ?? [];
    const [index, setIndex] = useState(0);
    const [selected, setSelected] = useState(null);
    const [scrollNote, setScrollNote] = useState(null);
    const scrollBySeq = useRef(new Map());
    const pendingScrollSeq = useRef(null);
    const frameRef = useRef(null);
    const inspectAt = useCallback((clientX, clientY, mode, frameLocal = true) => {
        const iframe = frameRef.current;
        const content = iframe?.contentDocument;
        if (!iframe || !content)
            return;
        // injected frame listeners already report frame-viewport coordinates; only
        // parent-level events need the iframe-rect translation
        const rect = iframe.getBoundingClientRect();
        const x = frameLocal ? clientX : clientX - rect.left;
        const y = frameLocal ? clientY : clientY - rect.top;
        const el = typeof content.elementFromPoint === 'function' ? content.elementFromPoint(x, y) : null;
        if (!el)
            return;
        applyHover(content, el);
        if (mode === 'click') {
            const testid = el.getAttribute('data-testid');
            setSelected(`${el.tagName.toLowerCase()}${testid ? ` · testid ${testid}` : ''}${el.classList.length > 0 ? ` · class ${el.classList[0]}` : ''}`);
        }
    }, []);
    if (snapshots.length === 0) {
        return (_jsx("div", { "data-testid": "dom-replay-panel", children: _jsx(EmptyState, { testid: "dom-replay-absent", note: DEGRADE_NO_SNAPSHOTS, reason: "trace.captureDomSnapshots \u5F00\u542F\u540E\u6309\u951A\u70B9\u94FE\u91C7\u6837\u843D\u76D8\uFF1B\u672A\u5F00\u542F\u6216\u65E0\u951A\u65F6\u5982\u5B9E\u7F3A\u5E2D\u3002" }) }));
    }
    const activeIndex = Math.min(index, snapshots.length - 1);
    const active = snapshots[activeIndex];
    const before = activeIndex > 0 ? snapshots[activeIndex - 1] : undefined;
    const after = activeIndex < snapshots.length - 1 ? snapshots[activeIndex + 1] : undefined;
    const scrollerOf = (frame) => frame?.contentDocument?.scrollingElement ?? null;
    const onMouseMove = (event) => inspectAt(event.clientX, event.clientY, 'move', false);
    const onClick = (event) => inspectAt(event.clientX, event.clientY, 'click', false);
    const onClickCenter = () => {
        const rect = frameRef.current?.getBoundingClientRect();
        if (rect)
            inspectAt(rect.left + rect.width / 2, rect.top + rect.height / 2, 'click', false);
    };
    const saveScroll = () => {
        const scroller = scrollerOf(frameRef.current);
        if (scroller)
            scrollBySeq.current.set(active.seq, scroller.scrollTop);
    };
    const restoreScrollSeq = (seq) => {
        const scroller = scrollerOf(frameRef.current);
        if (!scroller)
            return;
        scroller.scrollTop = scrollBySeq.current.get(seq) ?? 0;
        setScrollNote(`scrollTop ${scroller.scrollTop}（切换恢复）`);
    };
    const restoreScroll = (target) => {
        pendingScrollSeq.current = target.seq;
    };
    return (_jsxs("div", { className: "space-y-3", "data-testid": "dom-replay-panel", children: [_jsxs("div", { className: "flex flex-wrap items-center gap-2 text-xs", children: [_jsxs(Badge, { variant: "outline", children: ["DOM \u5FEB\u7167 ", snapshots.length] }), spec.trace?.domTruncated ? _jsx(Badge, { variant: "outline", "data-testid": "dom-replay-truncated", children: "\u5FEB\u7167\u5DF2\u622A\u65AD\uFF0820 \u4E0A\u9650\uFF09" }) : null, spec.trace?.frameStrategy && spec.trace.frameStrategy !== 'off' ? (_jsxs(Badge, { variant: "outline", "data-testid": "dom-replay-strategy", children: ["\u5E27\u7B56\u7565 ", spec.trace.frameStrategy, spec.trace.frameStrategy === 'every-event' ? '（b 档：逐锚强制帧，体积随锚线性增长）' : '（c 档：仅合成器静默补帧）'] })) : null, _jsx("span", { className: "text-muted-foreground", children: FILE_VIEW_NOTE })] }), _jsxs("div", { className: "flex flex-wrap items-center gap-2", children: [_jsx("div", { className: "flex max-w-full items-center gap-1 overflow-x-auto overscroll-x-contain pb-1", "data-testid": "dom-replay-anchor-picker", children: snapshots.map((snap, snapIndex) => (_jsxs(Button, { size: "sm", variant: snap.seq === active.seq ? 'default' : 'outline', "data-testid": "dom-replay-anchor", "data-seq": snap.seq, "data-at": snap.at, className: "h-auto flex-col px-2 py-1 font-mono text-xs leading-tight", onClick: () => {
                                saveScroll();
                                setIndex(snapshots.findIndex((entry) => entry.seq === snap.seq));
                                setSelected(null);
                            }, children: [_jsxs("span", { children: ["#", snap.seq] }), _jsxs("span", { className: "text-[10px] font-normal opacity-70", children: ["+", snap.at, "ms"] }), _jsx("span", { "aria-hidden": true, className: "text-[10px]", children: snapIndex === 0 ? '↓' : snapIndex === snapshots.length - 1 ? '↑' : '·' })] }, snap.seq))) }), _jsx(Button, { size: "sm", variant: "outline", disabled: activeIndex === 0, onClick: () => { saveScroll(); setIndex(activeIndex - 1); restoreScroll(before); }, "data-testid": "dom-replay-step-back", children: "\u2190 \u524D\u4E00\u951A" }), _jsx(Button, { size: "sm", variant: "outline", disabled: activeIndex >= snapshots.length - 1, onClick: () => { saveScroll(); setIndex(activeIndex + 1); restoreScroll(after); }, "data-testid": "dom-replay-step-forward", children: "\u540E\u4E00\u951A \u2192" }), scrollNote ? _jsx("span", { className: "text-xs text-muted-foreground", "data-testid": "dom-replay-scroll", children: scrollNote }) : null] }), _jsxs("div", { className: "grid gap-2 lg:grid-cols-[minmax(0,2fr)_minmax(0,1fr)]", "data-testid": "dom-replay-layout", children: [_jsxs("div", { onMouseMove: onMouseMove, onClick: onClick, onKeyDown: (event) => {
                            if (event.key === 'Enter')
                                onClickCenter();
                        }, role: "button", tabIndex: 0, className: "space-y-2 rounded border p-2", "data-testid": "dom-replay-stage", children: [_jsxs("p", { className: "text-xs text-muted-foreground", children: ["\u951A #", active.seq, " \u00B7 t=+", active.at, "ms \u00B7 \u79FB\u5165\u9AD8\u4EAE / \u70B9\u51FB\u9009\u4E2D\uFF08\u7236\u6587\u6863 contentDocument.elementFromPoint \u5408\u6210\u68C0\u89C6\uFF09"] }), _jsx(SnapshotPane, { snapshot: active, mainRef: (frame) => (frameRef.current = frame), onInspect: inspectAt, onFrameLoad: () => {
                                    // the reconstructed document reloads on every anchor switch — scroll
                                    // positions must be re-applied at load time, not at click time
                                    const pending = pendingScrollSeq.current;
                                    pendingScrollSeq.current = null;
                                    if (pending !== null)
                                        restoreScrollSeq(pending);
                                } }), selected ? _jsx("p", { className: "text-xs font-mono", "data-testid": "dom-replay-selected", children: selected }) : null] }), _jsxs("div", { className: "space-y-2", "data-testid": "dom-replay-dual", children: [_jsx("p", { className: "text-xs font-medium text-muted-foreground", children: "Before / After \u76F8\u90BB\u951A\uFF08\u540C\u5C4F\u5E76\u6392\uFF0C\u5BF9\u9F50 PW \u53C2\u8003\u5F62\u6001\uFF09" }), before ? _jsx(SnapshotPane, { snapshot: before, side: "before" }) : _jsx("p", { className: "text-xs text-muted-foreground", "data-testid": "dom-replay-before-absent", children: "\u65E0\u66F4\u65E9\u951A\uFF08\u9996\u951A\uFF09" }), after ? _jsx(SnapshotPane, { snapshot: after, side: "after" }) : _jsx("p", { className: "text-xs text-muted-foreground", "data-testid": "dom-replay-after-absent", children: "\u65E0\u66F4\u665A\u951A\uFF08\u672B\u951A\uFF09" })] })] }), _jsx(AxTreePanel, { snapshot: active })] }));
}
