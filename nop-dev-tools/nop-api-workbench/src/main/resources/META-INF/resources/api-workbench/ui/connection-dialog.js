/**
 * Create/edit connection dialog (P0-5): form-based instead of prompt chains,
 * token masked with a reveal toggle (D-08), remote flag auto-detected.
 */

import {h, clear} from './components.js';
import {detectRemote, normalizeBaseUrl} from '../core/connections.js';

export function openConnectionDialog({connection, onSave}) {
    const isEdit = Boolean(connection && connection.id);
    const overlay = h('div', {class: 'aw-dialog-overlay', role: 'presentation'});

    const nameInput = h('input', {class: 'aw-input', value: connection?.name || '', placeholder: 'My nop app'});
    const urlInput = h('input', {
        class: 'aw-input',
        value: connection?.url || '',
        placeholder: 'http://127.0.0.1:8080',
        oninput: () => {
            remoteCheckbox.checked = detectRemote(urlInput.value);
        }
    });
    const tokenInput = h('input', {class: 'aw-input', type: 'password', value: connection?.token || ''});
    const revealBtn = h('button', {
        class: 'aw-btn',
        title: 'Show/hide token',
        onclick: () => {
            tokenInput.type = tokenInput.type === 'password' ? 'text' : 'password';
        }
    }, '👁');
    const remoteCheckbox = h('input', {type: 'checkbox', checked: connection ? Boolean(connection.remote) : true});

    function close() {
        overlay.remove();
    }

    function save() {
        const url = normalizeBaseUrl(urlInput.value);
        if (!url) {
            urlInput.focus();
            return;
        }
        onSave({
            id: connection?.id,
            name: nameInput.value.trim() || url,
            url,
            token: tokenInput.value,
            remote: remoteCheckbox.checked
        });
        close();
    }

    const dialog = h('div', {class: 'aw-dialog', role: 'dialog', 'aria-modal': 'true'},
            h('div', {class: 'aw-docs__title'}, isEdit ? 'Edit connection' : 'New connection'),
            h('label', {class: 'aw-rest__arg-label'}, 'Name'), nameInput,
            h('label', {class: 'aw-rest__arg-label'}, 'Base URL'), urlInput,
            h('div', {class: 'aw-rest__arg'},
                    h('label', {class: 'aw-rest__arg-label'},
                            'Token ', h('span', {class: 'aw-docs__meta'}, '(stored in browser only)'),
                            revealBtn),
                    tokenInput),
            h('label', {class: 'aw-rest__arg-label'},
                    remoteCheckbox,
                    h('span', null, ' Remote (route through the server proxy)')),
            h('div', {class: 'aw-dialog__actions'},
                    h('button', {class: 'aw-btn', onclick: close}, 'Cancel'),
                    h('button', {class: 'aw-btn aw-btn--primary', onclick: save}, 'Save'))
    );

    overlay.append(dialog);
    overlay.addEventListener('click', e => {
        if (e.target === overlay)
            close();
    });
    document.body.append(overlay);
    nameInput.focus();
    return {close};
}
