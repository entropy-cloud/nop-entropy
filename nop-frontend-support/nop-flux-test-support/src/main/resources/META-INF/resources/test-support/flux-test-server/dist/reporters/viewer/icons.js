import { jsx as _jsx } from "react/jsx-runtime";
function mk(name, paths) {
    const Component = ({ size = 14, className }) => (_jsx("svg", { "data-flux-icon": name, width: size, height: size, viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", strokeWidth: "1.5", strokeLinecap: "round", strokeLinejoin: "round", "aria-hidden": true, focusable: "false", className: className, children: paths.map((p) => {
            const d = typeof p === 'string' ? p : p.d;
            const filled = typeof p !== 'string' && p.fill;
            const key = `${d.slice(0, 12)}-${d.length}-${filled ? 'f' : 's'}`;
            return filled ? _jsx("path", { d: d, fill: "currentColor", stroke: "none" }, key) : _jsx("path", { d: d }, key);
        }) }));
    Component.displayName = `Flux${name}Icon`;
    return Component;
}
export const SearchIcon = mk('search', ['M11 19a8 8 0 1 0 0-16 8 8 0 0 0 0 16Z', 'M21 21l-4.35-4.35']);
export const ChevronRightIcon = mk('chevron-right', ['M9 18l6-6-6-6']);
export const CopyIcon = mk('copy', ['M9 9h13v13H9z', 'M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1']);
export const CheckIcon = mk('check', ['M20 6 9 17l-5-5']);
export const ClockIcon = mk('clock', ['M12 22a10 10 0 1 0 0-20 10 10 0 0 0 0 20Z', 'M12 6v6l4 2']);
export const GlobeIcon = mk('globe', ['M12 22a10 10 0 1 0 0-20 10 10 0 0 0 0 20Z', 'M2 12h20', 'M12 2a15.3 15.3 0 0 1 4 10 15.3 15.3 0 0 1-4 10 15.3 15.3 0 0 1-4-10 15.3 15.3 0 0 1 4-10Z']);
export const TerminalIcon = mk('terminal', ['M4 17l6-6-6-6', 'M12 19h8']);
export const CameraIcon = mk('camera', ['M23 19a2 2 0 0 1-2 2H3a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h4l2-3h6l2 3h4a2 2 0 0 1 2 2Z', 'M16 13a4 4 0 1 1-8 0 4 4 0 0 1 8 0Z']);
export const ListIcon = mk('list', ['M8 6h13', 'M8 12h13', 'M8 18h13', 'M3 6h.01', 'M3 12h.01', 'M3 18h.01']);
export const HistoryIcon = mk('history', ['M3 3v5h5', 'M3.05 13A9 9 0 1 0 6 5.3L3 8', 'M12 7v5l3 3']);
export const SunIcon = mk('sun', ['M12 17a5 5 0 1 0 0-10 5 5 0 0 0 0 10Z', 'M12 1v2', 'M12 21v2', 'M4.22 4.22l1.42 1.42', 'M18.36 18.36l1.42 1.42', 'M1 12h2', 'M21 12h2', 'M4.22 19.78l1.42-1.42', 'M18.36 5.64l1.42-1.42']);
export const MoonIcon = mk('moon', ['M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79Z']);
export const AlertTriangleIcon = mk('alert-triangle', ['M10.29 3.86 1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0Z', 'M12 9v4', 'M12 17h.01']);
export const ExternalLinkIcon = mk('external-link', ['M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6', 'M15 3h6v6', 'M10 14 21 3']);
export const FlaskIcon = mk('flask', ['M10 2v7.527a2 2 0 0 1-.211.896L4.72 20.55a1 1 0 0 0 .9 1.45h12.76a1 1 0 0 0 .9-1.45l-5.069-10.127A2 2 0 0 1 14 9.527V2', 'M8.5 2h7', 'M7 16h10']);
export const ActivityIcon = mk('activity', ['M22 12h-4l-3 9L9 3l-3 9H2']);
export const InfoIcon = mk('info', ['M12 22a10 10 0 1 0 0-20 10 10 0 0 0 0 20Z', 'M12 16v-4', 'M12 8h.01']);
export const CircleCheckIcon = mk('circle-check', ['M22 11.08V12a10 10 0 1 1-5.93-9.14', 'M22 4 12 14.01l-3-3']);
export const CircleXIcon = mk('circle-x', ['M12 22a10 10 0 1 0 0-20 10 10 0 0 0 0 20Z', 'M15 9l-6 6', 'M9 9l6 6']);
export const HourglassIcon = mk('hourglass', ['M5 22h14', 'M5 2h14', 'M17 22v-4.172a2 2 0 0 0-.586-1.414L12 12l-4.414 4.414A2 2 0 0 0 7 17.828V22', 'M7 2v4.172a2 2 0 0 0 .586 1.414L12 12l4.414-4.414A2 2 0 0 0 17 6.172V2']);
export const PlayIcon = mk('play', ['M6 4l14 8-14 8V4Z']);
export const EyeIcon = mk('eye', ['M1 12s4-8 11-8 11 8 11 8-4 8-11 8-11-8-11-8Z', 'M15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0Z']);
export const BoxIcon = mk('box', ['M21 8l-9-5-9 5v8l9 5 9-5V8Z', 'M3.3 7.6 12 12.5l8.7-4.9', 'M12 22V12.5']);
