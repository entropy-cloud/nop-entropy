/**
 * Environment variables with {{var}} interpolation and connection-scoped base
 * URL switch (P0-6, design D-08). Secrets render masked and never enter exports.
 */

import {Store} from './store.js';

const VAR_PATTERN = /\{\{\s*([A-Za-z_][A-Za-z0-9_.]*)\s*\}\}/g;

export class EnvStore {
    constructor(namespace = 'nop-api-workbench', storage) {
        this._store = new Store(namespace, 'envs', {envs: {}, current: null}, storage);
    }

    get state() {
        return this._store.state;
    }

    setEnv(name, vars) {
        this._store.update(state => ({envs: {...state.envs, [name]: vars || {}}, current: state.current || name}));
    }

    select(name) {
        this._store.update(state => ({...state, current: name}));
    }

    deleteEnv(name) {
        this._store.update(state => {
            const envs = {...state.envs};
            delete envs[name];
            const current = state.current === name ? Object.keys(envs)[0] || null : state.current;
            return {...state, envs, current};
        });
    }

    setVar(envName, key, value) {
        this._store.update(state => {
            const vars = {...(state.envs[envName] || {})};
            if (value === null)
                delete vars[key];
            else
                vars[key] = value;
            return {...state, envs: {...state.envs, [envName]: vars}};
        });
    }

    currentVars() {
        const state = this._store.state;
        return state.current ? (state.envs[state.current] || {}) : {};
    }

    /**
     * Replaces {{var}} placeholders with current environment values; unknown
     * placeholders are left verbatim so they stay visible while debugging.
     */
    interpolate(text) {
        if (text == null)
            return text;
        const vars = this.currentVars();
        return String(text).replace(VAR_PATTERN, (match, name) => {
            const value = vars[name];
            return value === undefined ? match : String(value);
        });
    }

    exportSansSecrets() {
        const state = this._store.state;
        const envs = {};
        for (const [name, vars] of Object.entries(state.envs)) {
            envs[name] = {};
            for (const [k, v] of Object.entries(vars || {})) {
                envs[name][k] = k.toLowerCase().includes('secret') || k.toLowerCase().includes('token')
                        ? '<redacted>' : v;
            }
        }
        return {envs, current: state.current};
    }
}
