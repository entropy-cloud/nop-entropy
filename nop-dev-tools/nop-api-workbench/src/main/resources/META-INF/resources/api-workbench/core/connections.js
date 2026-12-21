/**
 * Connection management: named workbench connections to Nop applications
 * (P0-5). Tokens stay in the store only in-memory/localStorage (design D-08)
 * and are never written to exports.
 */

import {Store} from './store.js';

const MAX_CONNECTIONS = 50;
const MAX_HISTORY_PER_CONNECTION = 200;

/** True for URLs outside the local loopback defaults (drives proxy routing). */
export function detectRemote(url) {
    if (!url)
        return true;
    return !/\/\/(127\.0\.0\.1|localhost|::1)([:/]|$)/.test(url);
}

/** Strips trailing slashes and interpolates nothing (kept hook for env). */
export function normalizeBaseUrl(url) {
    return (url || '').trim().replace(/\/+$/, '');
}

export class ConnectionStore {
    constructor(namespace = 'nop-api-workbench', storage) {
        this._store = new Store(namespace, 'connections', {list: [], currentId: null}, storage);
    }

    get state() {
        return this._store.state;
    }

    subscribe(listener) {
        return this._store.subscribe(listener);
    }

    list() {
        return this._store.state.list;
    }

    current() {
        const state = this._store.state;
        return state.list.find(c => c.id === state.currentId) || null;
    }

    add(connection) {
        const id = connection.id || `conn-${Date.now()}-${Math.floor(Math.random() * 1e6)}`;
        this._store.update(state => ({
            list: [...state.list.slice(0, MAX_CONNECTIONS - 1), {...connection, id}],
            currentId: state.currentId || id
        }));
        return id;
    }

    update(id, patch) {
        this._store.update(state => ({
            ...state,
            list: state.list.map(c => c.id === id ? {...c, ...patch} : c)
        }));
    }

    remove(id) {
        this._store.update(state => {
            const list = state.list.filter(c => c.id !== id);
            return {list, currentId: state.currentId === id ? (list[0]?.id ?? null) : state.currentId};
        });
    }

    select(id) {
        this._store.update(state => ({...state, currentId: id}));
    }

    /**
     * Exportable snapshot never contains secrets (design D-08 / P1-14).
     */
    exportSansSecrets() {
        return {
            connections: this._store.state.list.map(c => ({
                id: c.id,
                name: c.name,
                url: c.url,
                token: c.token ? '<redacted>' : undefined
            }))
        };
    }
}

/**
 * Request history scoped per connection, newest first (P0-10).
 */
export class HistoryStore {
    constructor(namespace = 'nop-api-workbench', storage) {
        this._store = new Store(namespace, 'history', {entries: {}}, storage);
    }

    push(connectionId, entry) {
        this._store.update(state => {
            const all = [{...entry, ts: entry.ts || Date.now()}, ...(state.entries[connectionId] || [])];
            const capped = all.slice(0, MAX_HISTORY_PER_CONNECTION);
            return {entries: {...state.entries, [connectionId]: capped}};
        });
    }

    forConnection(connectionId) {
        return this._store.state.entries[connectionId] || [];
    }
}
