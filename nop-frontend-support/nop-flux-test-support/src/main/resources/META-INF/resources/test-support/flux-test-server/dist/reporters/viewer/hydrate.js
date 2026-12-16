import { jsx as _jsx } from "react/jsx-runtime";
import { hydrateRoot } from 'react-dom/client';
import { ReportViewerApp, ViewerLoading } from './app.js';
const container = document.getElementById('root');
const report = window.__FLUX_REPORT__;
if (!container) {
    document.body.textContent = 'report container missing (#root)';
}
else if (!report) {
    hydrateRoot(container, _jsx(ViewerLoading, { note: "report data missing (window.__FLUX_REPORT__)" }));
}
else {
    hydrateRoot(container, _jsx(ReportViewerApp, { report: report }));
}
