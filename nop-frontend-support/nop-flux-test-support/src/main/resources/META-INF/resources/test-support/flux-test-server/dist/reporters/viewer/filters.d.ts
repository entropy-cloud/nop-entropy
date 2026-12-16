import type { ViewerSpec, ViewerStatus } from './types.js';
/**
 * Pure viewer interaction model (TR4 Phase 2): filtering, search, tag and
 * duration sorting plus URL-hash persistence are plain functions so they are
 * unit-testable without a DOM; the app layer only wires state to them.
 */
type StatusFilter = 'all' | ViewerStatus;
export type SortOrder = 'default' | 'duration-desc' | 'duration-asc';
export interface FilterState {
    status: StatusFilter;
    query: string;
    tag: string | null;
    sort: SortOrder;
}
export declare const DEFAULT_FILTER_STATE: FilterState;
export declare function matchesQuery(spec: ViewerSpec, query: string): boolean;
export declare function filterSpecs(specs: ViewerSpec[], state: FilterState): ViewerSpec[];
export declare function sortSpecs(specs: ViewerSpec[], order: SortOrder): ViewerSpec[];
/** All distinct tags across the visible run, ordered for stable chip rendering. */
export declare function collectTags(specs: ViewerSpec[]): string[];
export declare function serializeFilterState(state: FilterState): string;
export declare function parseFilterState(hash: string): FilterState;
export {};
//# sourceMappingURL=filters.d.ts.map