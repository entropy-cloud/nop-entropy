/**
 * Environment management dialog (P0-6 polish): create/delete environments and
 * edit their variables. Secret-ish keys render masked inputs with reveal.
 */

import {h, clear} from './components.js';

export function openEnvDialog({envStore, onChange}) {
    const overlay = h('div', {class: 'aw-dialog-overlay', role: 'presentation'});

    function render() {
        const state = envStore.state;
        const host = h('div', {class: 'aw-dialog', role: 'dialog', 'aria-modal': 'true'},
                h('div', {class: 'aw-docs__title'}, 'Environments'));

        for (const [name, vars] of Object.entries(state.envs)) {
            const rows = h('div', {class: 'aw-env__vars'});
            for (const [key, value] of Object.entries(vars || {})) {
                const secret = key.toLowerCase().includes('secret') || key.toLowerCase().includes('token');
                const input = h('input', {class: 'aw-input', type: secret ? 'password' : 'text', value});
                input.addEventListener('change', () => envStore.setVar(name, key, input.value));
                rows.append(h('div', {class: 'aw-rest__arg'},
                        h('code', {class: 'aw-code-inline'}, key),
                        input,
                        h('button', {
                            class: 'aw-btn',
                            title: 'Remove variable',
                            onclick: () => {
                                envStore.setVar(name, key, null);
                                render();
                            }
                        }, '✕')));
            }

            const newKey = h('input', {class: 'aw-input', placeholder: 'new key'});
            const newValue = h('input', {class: 'aw-input', placeholder: 'value'});
            rows.append(h('div', {class: 'aw-rest__arg'},
                    newKey, newValue,
                    h('button', {
                        class: 'aw-btn',
                        onclick: () => {
                            if (!newKey.value.trim())
                                return;
                            envStore.setVar(name, newKey.value.trim(), newValue.value);
                            render();
                        }
                    }, '+')));

            host.append(h('div', {class: 'aw-env__block'},
                    h('div', {class: 'aw-env__head'},
                            h('span', {class: 'aw-code-inline'}, name),
                            state.current === name
                                    ? h('span', {class: 'aw-badge aw-badge--ok'}, 'active')
                                    : h('button', {
                                        class: 'aw-btn',
                                        onclick: () => {
                                            envStore.select(name);
                                            render();
                                            if (onChange)
                                                onChange();
                                        }
                                    }, 'Use'),
                            h('button', {
                                class: 'aw-btn',
                                title: 'Delete environment',
                                onclick: () => {
                                    envStore.deleteEnv(name);
                                    render();
                                    if (onChange)
                                        onChange();
                                }
                            }, '🗑')),
                    rows));
        }

        const newName = h('input', {class: 'aw-input', placeholder: 'environment name'});
        host.append(h('div', {class: 'aw-rest__arg'},
                newName,
                h('button', {
                    class: 'aw-btn aw-btn--primary',
                    onclick: () => {
                        const name = newName.value.trim();
                        if (!name)
                            return;
                        envStore.setEnv(name, {});
                        render();
                        if (onChange)
                            onChange();
                    }
                }, '+ Add environment')));

        host.append(h('div', {class: 'aw-dialog__actions'},
                h('button', {class: 'aw-btn aw-btn--primary', onclick: () => {
                    overlay.remove();
                    if (onChange)
                        onChange();
                }}, 'Done')));

        clear(overlay);
        overlay.append(dialog);
    }

    const dialog = h('div', {class: 'aw-dialog'});
    overlay.addEventListener('click', e => {
        if (e.target === overlay)
            overlay.remove();
    });
    document.body.append(overlay);
    render();
    return {overlay};
}
