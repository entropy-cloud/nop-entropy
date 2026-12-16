import { constants, closeSync, fstatSync, lstatSync, mkdirSync, openSync, readdirSync, readSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { strToU8, zipSync } from 'fflate';
import { MAX_SHARE_RUN_BYTES, SHARE_RUN_FILE, readShareRun } from '../run-share.js';
const MAX_ARCHIVE_BYTES = 524_288;
function renderShareHtml(run) {
    const rows = run.packages.flatMap((evidence, index) => evidence.events.map((event) => `<tr><td>${index + 1}</td><td>${event.id}</td><td>${event.kind}</td><td>${event.level}</td><td>${event.code ?? ''}</td><td>${event.parent ?? ''}</td></tr>`));
    return `<!doctype html><html lang="en"><meta charset="utf-8"><title>Flux share evidence</title><h1>${run.status}</h1><p>${run.passed} passed · ${run.failed} failed</p><table><thead><tr><th>Package</th><th>Event</th><th>Kind</th><th>Level</th><th>Code</th><th>Parent</th></tr></thead><tbody>${rows.join('')}</tbody></table></html>`;
}
export function stageShareRun(input, output) {
    if (!lstatSync(input).isDirectory() || readdirSync(input).join('\0') !== SHARE_RUN_FILE)
        throw new Error('share-input');
    const filename = path.join(input, SHARE_RUN_FILE);
    if (!lstatSync(filename).isFile())
        throw new Error('share-input');
    const fd = openSync(filename, constants.O_RDONLY | (constants.O_NOFOLLOW ?? 0));
    let text;
    try {
        const stat = fstatSync(fd);
        if (!stat.isFile() || stat.size > MAX_SHARE_RUN_BYTES)
            throw new Error('share-input');
        const buffer = Buffer.alloc(MAX_SHARE_RUN_BYTES + 1);
        let length = 0;
        while (length < buffer.length) {
            const read = readSync(fd, buffer, length, buffer.length - length, null);
            if (!read)
                break;
            length += read;
        }
        text = new TextDecoder('utf-8', { fatal: true }).decode(buffer.subarray(0, length));
    }
    finally {
        closeSync(fd);
    }
    const run = readShareRun(text);
    mkdirSync(output, { mode: 0o700 });
    if (run.status !== 'shared')
        return run.status;
    const json = strToU8(JSON.stringify(run));
    const html = strToU8(renderShareHtml(run));
    if (json.length + html.length > MAX_ARCHIVE_BYTES)
        throw new Error('share-budget');
    const zip = zipSync({ 'index.html': html, 'run.json': json });
    if (zip.length > MAX_ARCHIVE_BYTES)
        throw new Error('share-budget');
    const options = { flag: 'wx', mode: 0o600 };
    writeFileSync(path.join(output, 'index.html'), html, options);
    writeFileSync(path.join(output, SHARE_RUN_FILE), json, options);
    writeFileSync(path.join(output, 'flux-share.zip'), zip, options);
    return run.status;
}
