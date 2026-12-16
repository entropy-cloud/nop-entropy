export interface KeyboardApi {
    /** Press a key chord, e.g. 'Enter', 'ControlOrMeta+a', 'Shift+ArrowDown'. */
    press(chord: string): Promise<void>;
    type(text: string): Promise<void>;
    down(key: string): Promise<void>;
    up(key: string): Promise<void>;
    /** True when the last press/type fell back to synthetic KeyboardEvents. */
    readonly lastSynthetic: boolean;
}
export interface MouseApi {
    move(x: number, y: number): Promise<void>;
    down(): Promise<void>;
    up(): Promise<void>;
    click(x: number, y: number, options?: {
        button?: 'left' | 'right';
    }): Promise<void>;
    wheel(deltaX: number, deltaY: number): Promise<void>;
}
export declare function createKeyboard(): KeyboardApi;
export declare function createMouse(): MouseApi;
//# sourceMappingURL=input.d.ts.map