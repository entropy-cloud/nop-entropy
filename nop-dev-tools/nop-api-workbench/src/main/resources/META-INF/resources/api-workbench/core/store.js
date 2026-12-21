/**
 * Minimal observable store with namespaced localStorage persistence.
 * No DOM dependency: persistence uses an injectable storage adapter so the
 * module stays testable under plain node (design 03-frontend-architecture).
 */

const DEFAULT_STORAGE = {
    getItem(key) {
        if (typeof localStorage === 'undefined')
            return null;
        return localStorage.getItem(key);
    },
    setItem(key, value) {
        if (typeof localStorage === 'undefined')
            return;
        localStorage.setItem(key, value);
    }
};

export class Store {
    /**
     * @param {string} namespace localStorage key prefix
     * @param {string} key store key inside the namespace
     * @param {*} initial default state
     * @param {object} [storage] {getItem,setItem} adapter (defaults to localStorage)
     */
    constructor(namespace, key, initial, storage = DEFAULT_STORAGE) {
        this._ns = namespace;
        this._key = key;
        this._storage = storage;
        this._listeners = [];
        this._state = this._load(initial);
    }

    get state() {
        return this._state;
    }

    subscribe(listener) {
        this._listeners.push(listener);
        return () => {
            const i = this._listeners.indexOf(listener);
            if (i >= 0)
                this._listeners.splice(i, 1);
        };
    }

    update(patch) {
        const next = typeof patch === 'function' ? patch(this._state) : {...this._state, ...patch};
        this._state = next;
        this._persist();
        for (const listener of this._listeners)
            listener(next);
        return next;
    }

    replace(state) {
        this._state = state;
        this._persist();
        for (const listener of this._listeners)
            listener(state);
        return state;
    }

    _load(initial) {
        try {
            const raw = this._storage.getItem(this._storageKey());
            if (raw == null)
                return initial;
            return {...initial, ...JSON.parse(raw)};
        } catch (e) {
            // corrupted persistence falls back to defaults; storage stays untouched
            return initial;
        }
    }

    _persist() {
        try {
            this._storage.setItem(this._storageKey(), JSON.stringify(this._state));
        } catch (e) {
            // persistence failures must not break the in-memory state
        }
    }

    _storageKey() {
        return `${this._ns}:${this._key}`;
    }
}
