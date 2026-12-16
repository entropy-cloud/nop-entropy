import { jsx as _jsx, jsxs as _jsxs } from "react/jsx-runtime";
// WT10 Phase 3: dependency-free trend sparkline (pure SVG, no chart library —
// Non-Goal constraint) plus the flake-rate four-tier color mapping shared by
// the viewer history panel and the console flake panel.
export function flakeRateTier(flakeRate) {
    if (flakeRate <= 0)
        return 0;
    if (flakeRate < 0.25)
        return 1;
    if (flakeRate < 0.5)
        return 2;
    return 3;
}
export function FlakeRateCell({ flakeRate }) {
    const pct = Math.round(flakeRate * 100);
    return (_jsxs("span", { className: `font-mono text-xs flux-flake-rate flux-flake-tier-${flakeRateTier(flakeRate)}`, "data-testid": "flake-rate", children: [pct, "%"] }));
}
const WIDTH = 160;
const HEIGHT = 40;
const PAD = 3;
/** Duration trend sparkline: one point per run, y = duration normalized to
 * [min, max] of the series itself (not the window max) so the shape reads. */
export function Sparkline({ series }) {
    if (series.length === 0)
        return null;
    const values = series.map((point) => point.durationMs);
    const min = Math.min(...values);
    const max = Math.max(...values);
    const span = max > min ? max - min : 1;
    const step = series.length > 1 ? (WIDTH - PAD * 2) / (series.length - 1) : 0;
    const points = series.map((point, index) => ({
        x: PAD + index * step,
        y: HEIGHT - PAD - ((point.durationMs - min) / span) * (HEIGHT - PAD * 2),
        failed: (point.failed ?? 0) > 0,
        runId: point.runId,
    }));
    const path = points.map((point) => `${point.x.toFixed(1)},${point.y.toFixed(1)}`).join(' ');
    return (_jsxs("svg", { width: WIDTH, height: HEIGHT, viewBox: `0 0 ${WIDTH} ${HEIGHT}`, "data-testid": "trend-sparkline", role: "img", "aria-label": "\u65F6\u957F\u8D8B\u52BF\u8FF7\u4F60\u56FE", children: [_jsx("polyline", { points: path, fill: "none", stroke: "currentColor", strokeWidth: "1.5", className: "text-primary" }), points.map((point) => (_jsx("circle", { cx: point.x, cy: point.y, r: 2.5, className: "fill-primary", "data-testid": "sparkline-point", children: _jsx("title", { children: `${point.runId}: ${series.find((entry) => entry.runId === point.runId)?.durationMs}ms` }) }, point.runId)))] }));
}
