import type { DebuggerApiView, Locator, LocatorOptions } from './types.js';
import { getRealInput, type RealInputFn } from './real-input.js';
import {
  nativeClearTimeout,
  nativeMonotonicNow,
  nativeSetTimeout,
  nativeSleep,
  nextPollIntervalMs,
} from './native-clock.js';

type DocGetter = () => Document;

const LOCATOR_PROBE = Symbol.for('flux-test.locator.probeNow');

interface LocatorProbeApi {
  queryOne(): Element | null;
  count(): number;
  isVisible(): boolean;
  readText(): { found: boolean; value: string | null };
  readAttr(name: string): { found: boolean; value: string | null };
  readInputValue(): { found: boolean; value: string | null };
  readEnabled(): { found: boolean; value: boolean | null };
  readonly intervalMs?: number;
}

type ProbeCarrier = Locator & { [LOCATOR_PROBE]?: LocatorProbeApi };

export function getLocatorProbe(locator: Locator): LocatorProbeApi | undefined {
  return (locator as ProbeCarrier)[LOCATOR_PROBE];
}

function isElementVisible(element: Element): boolean {
  const style = element.ownerDocument.defaultView?.getComputedStyle(element);
  if (style && (style.display === 'none' || style.visibility === 'hidden')) return false;
  return (element as HTMLElement).checkVisibility?.() !== false;
}

function readElementInputValue(element: Element): string {
  if (
    element instanceof HTMLInputElement ||
    element instanceof HTMLTextAreaElement ||
    element instanceof HTMLSelectElement
  ) {
    return element.value;
  }
  return element.getAttribute('value') ?? '';
}

function isElementEnabled(element: Element): boolean {
  if (
    element instanceof HTMLInputElement ||
    element instanceof HTMLTextAreaElement ||
    element instanceof HTMLSelectElement ||
    element instanceof HTMLButtonElement
  ) {
    return !element.disabled;
  }
  return true;
}

function realInput(): RealInputFn | undefined {
  return getRealInput();
}

async function waitAnimationFrames(count: number): Promise<void> {
  if (typeof globalThis.requestAnimationFrame === 'function') {
    for (let i = 0; i < count; i++) {
      await new Promise<void>((resolve) => {
        let settled = false;
        const done = () => {
          if (!settled) {
            settled = true;
            resolve();
          }
        };
        const timer = nativeSetTimeout(done, 50);
        globalThis.requestAnimationFrame(() => {
          nativeClearTimeout(timer);
          done();
        });
      });
    }
    return;
  }
  await nativeSleep(16 * count);
}

async function centerOf(element: Element): Promise<{ x: number; y: number }> {
  const initialRect = element.getBoundingClientRect();
  const inViewport =
    initialRect.width > 0 &&
    initialRect.height > 0 &&
    initialRect.left >= 0 &&
    initialRect.top >= 0 &&
    initialRect.right <= window.innerWidth &&
    initialRect.bottom <= window.innerHeight;
  let rect = initialRect;
  if (!inViewport) {
    element.scrollIntoView({
      block: 'center',
      inline: 'center',
      behavior: 'instant' as ScrollBehavior,
    });
    await waitAnimationFrames(2);
    rect = element.getBoundingClientRect();
  }
  const x = Math.min(Math.max(rect.left + rect.width / 2, 1), window.innerWidth - 1);
  const y = Math.min(Math.max(rect.top + rect.height / 2, 1), window.innerHeight - 1);
  return { x, y };
}

export function createLocator(
  getDoc: DocGetter,
  selector: string,
  options: LocatorOptions = {},
  getApi: () => DebuggerApiView | undefined = () => undefined,
): Locator {
  const defaultTimeoutMs = () => options.timeoutMs ?? 5_000;
  const predicate = options.predicate;
  const matches = (element: Element): boolean => (predicate ? predicate(element) : true);
  const queryAll = (): Element[] => Array.from(getDoc().querySelectorAll(selector)).filter(matches);
  const queryOne = (): Element | null =>
    Array.from(getDoc().querySelectorAll(selector)).find(matches) ?? null;

  const retry = async <T>(probe: () => T | null, timeoutMs: number): Promise<T> => {
    const deadline = nativeMonotonicNow() + timeoutMs;
    const explicitIntervalMs = options.intervalMs;
    let attempt = 0;
    let result = probe();
    while (result === null || result === false) {
      const remaining = deadline - nativeMonotonicNow();
      if (remaining <= 0) break;
      await nativeSleep(Math.min(nextPollIntervalMs(attempt++, explicitIntervalMs), remaining));
      result = probe();
    }
    if (result === null || result === false) {
      throw new Error(
        `locator timeout: ${selector} did not satisfy condition within ${timeoutMs}ms`,
      );
    }
    return result as T;
  };

  const stabilityGate = async (): Promise<void> => {
    const tracker = getApi()?.getStability;
    if (!tracker || tracker().stable) return;
    const deadline = nativeMonotonicNow() + 2_000;
    while (!tracker().stable && nativeMonotonicNow() < deadline) {
      await nativeSleep(10);
    }
  };

  const actionability = async (timeoutMs: number): Promise<Element> => {
    return retry(() => {
      const element = queryOne();
      return element && isElementVisible(element) ? element : null;
    }, timeoutMs);
  };

  const fire = (
    element: Element,
    type: string,
    init: EventInit = { bubbles: true, cancelable: true },
  ): boolean => {
    return element.dispatchEvent(new MouseEvent(type, init));
  };

  const act = async (
    timeoutMs: number,
    perform: (element: Element) => void | Promise<void>,
  ): Promise<void> => {
    const element = await actionability(timeoutMs);
    await perform(element);
    await stabilityGate();
  };

  const locatorObj: Locator = {
    async click(opts) {
      await act(opts?.timeoutMs ?? defaultTimeoutMs(), async (element) => {
        const real = realInput();
        if (real) {
          const { x, y } = await centerOf(element);
          await real('input.click', { x, y });
          return;
        }
        fire(element, 'pointerover');
        fire(element, 'mouseover');
        fire(element, 'pointerdown');
        fire(element, 'mousedown');
        fire(element, 'pointerup');
        fire(element, 'mouseup');
        if (element instanceof HTMLElement) element.click();
        else element.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
      });
    },
    async dblclick(opts) {
      await act(opts?.timeoutMs ?? defaultTimeoutMs(), (element) => {
        fire(element, 'dblclick');
      });
    },
    async fill(text, opts) {
      const timeoutMs = opts?.timeoutMs ?? defaultTimeoutMs();
      const element = await actionability(timeoutMs);
      if (!(element instanceof HTMLInputElement) && !(element instanceof HTMLTextAreaElement)) {
        throw new Error(`locator fill: element is not fillable: ${selector}`);
      }
      element.focus();
      const setter = Object.getOwnPropertyDescriptor(
        element instanceof HTMLInputElement
          ? HTMLInputElement.prototype
          : HTMLTextAreaElement.prototype,
        'value',
      )?.set;
      setter?.call(element, text);
      element.dispatchEvent(new Event('input', { bubbles: true }));
      element.dispatchEvent(new Event('change', { bubbles: true }));
      await stabilityGate();
    },
    async type(text, opts) {
      const timeoutMs = opts?.timeoutMs ?? defaultTimeoutMs();
      const element = await actionability(timeoutMs);
      if (!(element instanceof HTMLInputElement) && !(element instanceof HTMLTextAreaElement)) {
        throw new Error(`locator type: element is not typable: ${selector}`);
      }
      element.focus();
      for (const char of text) {
        element.value += char;
        element.dispatchEvent(new KeyboardEvent('keydown', { key: char, bubbles: true }));
        element.dispatchEvent(new Event('input', { bubbles: true }));
        element.dispatchEvent(new KeyboardEvent('keyup', { key: char, bubbles: true }));
      }
      await stabilityGate();
    },
    async press(key, opts) {
      await act(opts?.timeoutMs ?? defaultTimeoutMs(), (element) => {
        element.dispatchEvent(
          new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true }),
        );
        element.dispatchEvent(new KeyboardEvent('keypress', { key, bubbles: true }));
        element.dispatchEvent(new KeyboardEvent('keyup', { key, bubbles: true }));
      });
    },
    async hover(opts) {
      await act(opts?.timeoutMs ?? defaultTimeoutMs(), async (element) => {
        const real = realInput();
        if (real) {
          const { x, y } = await centerOf(element);
          await real('input.hover', { x, y });
          return;
        }
        fire(element, 'pointerover');
        fire(element, 'mouseover');
        fire(element, 'pointerenter', { bubbles: false });
        fire(element, 'mouseenter', { bubbles: false });
      });
    },
    async text(opts) {
      await retry(() => queryOne(), opts?.timeoutMs ?? defaultTimeoutMs());
      const element = queryOne() as HTMLElement;
      return element.innerText ?? element.textContent ?? '';
    },
    async innerHTML(opts) {
      await retry(() => (queryOne() ? queryOne() : null), opts?.timeoutMs ?? defaultTimeoutMs());
      return (queryOne() as Element).innerHTML;
    },
    async inputValue(opts) {
      await retry(() => (queryOne() ? queryOne() : null), opts?.timeoutMs ?? defaultTimeoutMs());
      const element = queryOne();
      return element ? readElementInputValue(element) : '';
    },
    async attr(name, opts) {
      await retry(() => queryOne(), opts?.timeoutMs ?? defaultTimeoutMs());
      return queryOne()?.getAttribute(name) ?? null;
    },
    async isVisible(opts) {
      try {
        await retry(
          () => {
            const element = queryOne();
            return element && isElementVisible(element) ? element : null;
          },
          opts?.timeoutMs ?? Math.min(defaultTimeoutMs(), 1_000),
        );
        return true;
      } catch {
        return false;
      }
    },
    async isEnabled(opts) {
      try {
        await retry(() => queryOne(), opts?.timeoutMs ?? Math.min(defaultTimeoutMs(), 1_000));
        const element = queryOne();
        return element ? isElementEnabled(element) : false;
      } catch {
        return false;
      }
    },
    async count() {
      return queryAll().length;
    },
    nth(index: number) {
      return createIndexedLocator(getDoc, selector, index, options, getApi);
    },
    first() {
      return this.nth(0);
    },
    last() {
      return createIndexedLocator(getDoc, selector, -1, options, getApi);
    },
    locator(sub: string) {
      // descendant composition starts a fresh element set: the parent's
      // index/name predicate must NOT flow into the child (a nth()'d parent's
      // predicate tests elements against the parent's own match list).
      return createLocator(
        getDoc,
        `${selector} ${sub}`,
        { ...options, predicate: undefined },
        getApi,
      );
    },
    async boundingBox(opts) {
      await retry(() => (queryOne() ? queryOne() : null), opts?.timeoutMs ?? defaultTimeoutMs());
      const rect = (queryOne() as Element).getBoundingClientRect();
      return { x: rect.x, y: rect.y, width: rect.width, height: rect.height };
    },
    async selectOption(values, opts) {
      const timeoutMs = opts?.timeoutMs ?? defaultTimeoutMs();
      const element = await actionability(timeoutMs);
      if (!(element instanceof HTMLSelectElement)) {
        throw new Error(`locator selectOption: element is not a select: ${selector}`);
      }
      const wanted = Array.isArray(values) ? values : [values];
      for (const option of Array.from(element.options)) {
        option.selected = wanted.includes(option.value) || wanted.includes(option.label);
      }
      element.dispatchEvent(new Event('input', { bubbles: true }));
      element.dispatchEvent(new Event('change', { bubbles: true }));
      await stabilityGate();
    },
    async check(opts) {
      await setChecked(
        selector,
        opts?.timeoutMs ?? defaultTimeoutMs(),
        actionability,
        stabilityGate,
        true,
      );
    },
    async uncheck(opts) {
      await setChecked(
        selector,
        opts?.timeoutMs ?? defaultTimeoutMs(),
        actionability,
        stabilityGate,
        false,
      );
    },
    async waitFor(state, opts) {
      const timeoutMs = opts?.timeoutMs ?? defaultTimeoutMs();
      await retry(() => {
        const elements = queryAll();
        if (state === 'attached') {
          return elements.length > 0 ? elements[0]! : null;
        }
        if (state === 'visible') {
          const element = elements[0];
          return element && isElementVisible(element) ? element : null;
        }
        const element = elements[0];
        if (!element) return document.body;
        return !isElementVisible(element) ? document.body : null;
      }, timeoutMs);
    },
  };

  const probeApi: LocatorProbeApi = {
    queryOne,
    count: () => queryAll().length,
    isVisible: () => {
      const element = queryOne();
      return Boolean(element && isElementVisible(element));
    },
    readText: () => {
      const element = queryOne();
      if (!element) return { found: false, value: null };
      return {
        found: true,
        value: (element as HTMLElement).innerText ?? element.textContent ?? '',
      };
    },
    readAttr: (name: string) => {
      const element = queryOne();
      if (!element) return { found: false, value: null };
      return { found: true, value: element.getAttribute(name) };
    },
    readInputValue: () => {
      const element = queryOne();
      if (!element) return { found: false, value: null };
      return { found: true, value: readElementInputValue(element) };
    },
    readEnabled: () => {
      const element = queryOne();
      if (!element) return { found: false, value: null };
      return { found: true, value: isElementEnabled(element) };
    },
    intervalMs: options.intervalMs,
  };
  (locatorObj as ProbeCarrier)[LOCATOR_PROBE] = probeApi;
  return locatorObj;
}

function createIndexedLocator(
  getDoc: DocGetter,
  selector: string,
  index: number,
  options: LocatorOptions,
  getApi: () => DebuggerApiView | undefined,
): Locator {
  const basePredicate = options.predicate;
  const baseMatches = (element: Element): boolean =>
    basePredicate ? basePredicate(element) : true;
  const indexedPredicate = (element: Element): boolean => {
    const filtered = Array.from(getDoc().querySelectorAll(selector)).filter(baseMatches);
    if (filtered.length === 0) return false;
    const resolved = index < 0 ? filtered.length + index : index;
    return filtered[resolved] === element;
  };
  return createLocator(getDoc, selector, { ...options, predicate: indexedPredicate }, getApi);
}

async function setChecked(
  selector: string,
  timeoutMs: number,
  actionability: (timeoutMs: number) => Promise<Element>,
  stabilityGate: () => Promise<void>,
  checked: boolean,
): Promise<void> {
  const element = await actionability(timeoutMs);
  if (!(element instanceof HTMLInputElement)) {
    throw new Error(`locator check: element is not checkable: ${selector}`);
  }
  element.checked = checked;
  element.dispatchEvent(new Event('input', { bubbles: true }));
  element.dispatchEvent(new Event('change', { bubbles: true }));
  await stabilityGate();
}
