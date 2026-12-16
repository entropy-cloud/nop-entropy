export class FluxTestError extends Error {
    code;
    details;
    constructor(code, message, details = {}) {
        super(`${code}: ${message}`);
        this.name = 'FluxTestError';
        this.code = code;
        this.details = details;
    }
    toJSON() {
        return { code: this.code, message: this.message, details: this.details };
    }
}
export function isFluxTestError(value) {
    return value instanceof FluxTestError;
}
