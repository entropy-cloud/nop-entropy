"use strict";
var flux_test_driver = (() => {
  var __defProp = Object.defineProperty;
  var __getOwnPropDesc = Object.getOwnPropertyDescriptor;
  var __getOwnPropNames = Object.getOwnPropertyNames;
  var __hasOwnProp = Object.prototype.hasOwnProperty;
  var __export = (target, all) => {
    for (var name in all)
      __defProp(target, name, { get: all[name], enumerable: true });
  };
  var __copyProps = (to, from, except, desc) => {
    if (from && typeof from === "object" || typeof from === "function") {
      for (let key of __getOwnPropNames(from))
        if (!__hasOwnProp.call(to, key) && key !== except)
          __defProp(to, key, { get: () => from[key], enumerable: !(desc = __getOwnPropDesc(from, key)) || desc.enumerable });
    }
    return to;
  };
  var __toCommonJS = (mod) => __copyProps(__defProp({}, "__esModule", { value: true }), mod);

  // dist/index.js
  var index_exports = {};
  __export(index_exports, {
    WEB_ASSERT_DEFAULT_TIMEOUT_MS: () => WEB_ASSERT_DEFAULT_TIMEOUT_MS,
    accessibleName: () => accessibleName,
    armMutationNotify: () => armMutationNotify,
    buildFtGlobal: () => buildFtGlobal,
    buildRoleSelector: () => buildRoleSelector,
    collectLogBatch: () => collectLogBatch,
    collectUnignoredErrors: () => collectUnignoredErrors,
    createExpect: () => createExpect,
    createKeyboard: () => createKeyboard,
    createLocator: () => createLocator,
    createMouse: () => createMouse,
    createRoleLocator: () => createRoleLocator,
    createWebExpect: () => createWebExpect,
    expectNoPageErrors: () => expectNoPageErrors,
    getFt: () => getFt,
    getRealInput: () => getRealInput,
    installErrorRecorder: () => installErrorRecorder,
    installFt: () => installFt,
    matchesAccessibleName: () => matchesAccessibleName,
    notifyAssert: () => notifyAssert,
    notifyEvent: () => notifyEvent,
    requireKernel: () => requireKernel,
    toAssertResultPayload: () => toAssertResultPayload
  });

  // dist/escape-attr.js
  var escapeAttr = (value) => typeof CSS !== "undefined" && CSS.escape ? CSS.escape(value) : value.replace(/["\\]/g, "\\$&");

  // dist/native-clock.js
  var perf = typeof globalThis.performance !== "undefined" ? globalThis.performance : void 0;
  var boundPerfNow = perf && typeof perf.now === "function" ? perf.now.bind(perf) : void 0;
  var capturedTimeOrigin = perf && typeof perf.timeOrigin === "number" ? perf.timeOrigin : void 0;
  var boundDateNow = Date.now.bind(Date);
  var boundSetTimeout = globalThis.setTimeout.bind(globalThis);
  var boundClearTimeout = globalThis.clearTimeout.bind(globalThis);
  var boundSetInterval = globalThis.setInterval.bind(globalThis);
  function nativeMonotonicNow() {
    if (boundPerfNow) {
      return (capturedTimeOrigin ?? 0) + boundPerfNow();
    }
    return boundDateNow();
  }
  function nativeDateNow() {
    return boundDateNow();
  }
  function nativeSleep(ms) {
    return new Promise((resolve) => {
      boundSetTimeout(resolve, ms);
    });
  }
  var nativeSetTimeout = boundSetTimeout;
  var nativeClearTimeout = boundClearTimeout;
  var nativeSetInterval = boundSetInterval;
  var POLL_BACKOFF_STEPS_MS = [10, 20, 50];
  function nextPollIntervalMs(attempt, explicitIntervalMs) {
    if (explicitIntervalMs !== void 0)
      return explicitIntervalMs;
    return POLL_BACKOFF_STEPS_MS[Math.min(attempt, POLL_BACKOFF_STEPS_MS.length - 1)];
  }

  // dist/helpers.js
  async function expectNoPageErrors(ft, marker) {
    const latest = await ft.evaluate("window.__NOP_DEBUGGER_API__ && window.__NOP_DEBUGGER_API__.getLatestErrors ? window.__NOP_DEBUGGER_API__.getLatestErrors() : []");
    if (latest.length > 0) {
      const first = JSON.stringify(latest[0])?.slice(0, 300);
      throw new Error(`page errors detected${marker ? ` (${marker})` : ""}: ${latest.length} tracked; first: ${first}`);
    }
  }
  function monotonicNow() {
    return nativeMonotonicNow();
  }

  // dist/types.js
  var WHY_SEMANTIC_LIST_CAP = 20;

  // dist/expect.js
  function summarizeWhyReport(report) {
    const parts = report.parts.slice(0, WHY_SEMANTIC_LIST_CAP).map((part) => ({ category: part.category, verdict: part.verdict }));
    const evidence = report.evidence.slice(0, WHY_SEMANTIC_LIST_CAP).map((entry) => ({ type: entry.type, target: entry.target, label: entry.label }));
    const truncated = report.parts.length > WHY_SEMANTIC_LIST_CAP || report.evidence.length > WHY_SEMANTIC_LIST_CAP;
    return {
      verdict: report.verdict,
      confidence: report.confidence,
      parts,
      evidence,
      ...report.screenshotTag !== void 0 ? { screenshotTag: report.screenshotTag } : {},
      ...truncated ? { truncated: true } : {}
    };
  }
  function semanticOf(semantic) {
    return Object.keys(semantic).length > 0 ? semantic : void 0;
  }
  function createExpect(getApi, notify) {
    const check = (result, started) => {
      result.channel = "expect";
      if (started !== void 0)
        result.durationMs = nativeMonotonicNow() - started;
      notify(result);
      return result;
    };
    const requireInspect = (id) => {
      const api = getApi();
      if (!api)
        throw new Error("kernel-not-attached: no __NOP_DEBUGGER_API__");
      const inspect = typeof id === "number" ? api.inspectByCid?.(id) : resolveBySelector(api, id);
      if (!inspect) {
        throw new Error(`kernel-not-attached: cannot resolve cid "${id}"`);
      }
      return inspect;
    };
    const cidExpectation = (id) => {
      const semantic = semanticOf({ cid: id });
      const attachSchemaFrame = (inspect) => {
        if (semantic && inspect.schemaFrame && semantic.schemaFrame === void 0) {
          semantic.schemaFrame = inspect.schemaFrame;
        }
        return inspect;
      };
      const checkCid = (result, started) => check(semantic ? { ...result, semantic } : result, started);
      const readMeta = () => attachSchemaFrame(requireInspect(id)).metaSummary ?? {};
      const readProps = () => attachSchemaFrame(requireInspect(id)).propsSummary ?? {};
      const renderedCheck = (expected, because) => {
        const t0 = nativeMonotonicNow();
        let inspect;
        try {
          inspect = attachSchemaFrame(requireInspect(id));
        } catch (err) {
          return checkCid({ passed: false, kind: "rendered", actual: null, expected, because: String(err) }, t0);
        }
        return checkCid({
          passed: inspect.mounted === expected,
          kind: "rendered",
          actual: inspect.mounted,
          expected,
          because: inspect.mounted === expected ? void 0 : `${because ? `${because} \u2014 ` : ""}cid ${id} mounted=${inspect.mounted}`
        }, t0);
      };
      return {
        async meta(expected) {
          const t0 = nativeMonotonicNow();
          const actual = readMeta();
          const mismatches = Object.entries(expected).filter(([key, value]) => actual[key] !== value);
          return checkCid({
            passed: mismatches.length === 0,
            kind: "meta",
            actual,
            expected,
            because: mismatches.length === 0 ? void 0 : `meta mismatch: ${mismatches.map(([k]) => k).join(",")}`
          }, t0);
        },
        async prop(name, expected) {
          const t0 = nativeMonotonicNow();
          const actual = readProps()[name];
          return checkCid({
            passed: actual === expected,
            kind: "prop",
            actual,
            expected,
            because: actual === expected ? void 0 : `prop ${name} actual=${JSON.stringify(actual)}`
          }, t0);
        },
        rendered: async () => renderedCheck(true),
        async visible() {
          const t0 = nativeMonotonicNow();
          let actual;
          try {
            const meta = attachSchemaFrame(requireInspect(id)).metaSummary ?? {};
            actual = meta.visible ?? requireInspect(id).mounted;
          } catch (err) {
            return checkCid({ passed: false, kind: "visible", actual: null, expected: true, because: String(err) }, t0);
          }
          return checkCid({
            passed: actual === true,
            kind: "visible",
            actual,
            expected: true,
            because: actual === true ? void 0 : `cid ${id} visible=${String(actual)}`
          }, t0);
        },
        async hidden() {
          const t0 = nativeMonotonicNow();
          let actual;
          try {
            const inspect = attachSchemaFrame(requireInspect(id));
            const meta = inspect.metaSummary ?? {};
            actual = meta.visible ?? inspect.mounted;
          } catch {
            actual = false;
          }
          return checkCid({
            passed: actual === false,
            kind: "visible",
            actual,
            expected: false,
            because: actual === false ? void 0 : `cid ${id} visible=${String(actual)}`
          }, t0);
        },
        not: {
          rendered: async (options) => renderedCheck(false, options?.because)
        }
      };
    };
    const whyExpectation = (id) => {
      const readWhy = async () => {
        const api = getApi();
        if (!api)
          throw new Error("kernel-not-attached: no __NOP_DEBUGGER_API__");
        const inspect = typeof id === "number" ? api.inspectByCid?.(id) : resolveBySelector(api, String(id));
        const cid = inspect?.cid ?? (typeof id === "number" ? id : Number(id));
        const report = await api.why?.(cid);
        if (!report)
          throw new Error(`kernel-not-attached: why channel unavailable for cid ${id}`);
        return report;
      };
      const whyCheck = async (kind, expected, because, evaluate) => {
        const t0 = nativeMonotonicNow();
        let actual = null;
        let passed = false;
        let note = because;
        let semantic;
        try {
          const report = await readWhy();
          semantic = semanticOf({ why: summarizeWhyReport(report) });
          const outcome = evaluate(report);
          actual = outcome.actual;
          passed = outcome.passed;
          if (!passed)
            note = `${note ? `${note} \u2014 ` : ""}${outcome.detail}`;
        } catch (err) {
          note = `${note ? `${note} \u2014 ` : ""}${String(err instanceof Error ? err.message : err)}`;
        }
        return check({ passed, kind, actual, expected, because: note, ...semantic ? { semantic } : {} }, t0);
      };
      return {
        async verdict(expected, options) {
          return whyCheck("why", expected, options?.because, (report) => ({
            actual: report.verdict,
            passed: report.verdict === expected,
            detail: `why verdict actual=${report.verdict}`
          }));
        },
        async part(category, expectedVerdict, options) {
          return whyCheck("why-part", expectedVerdict, options?.because, (report) => {
            const part = report.parts.find((entry) => entry.category === category);
            const verdict = part?.verdict ?? null;
            return {
              actual: verdict,
              passed: verdict === expectedVerdict,
              detail: `why part ${category} actual=${String(verdict ?? "absent")}`
            };
          });
        },
        async evidenceType(type, options) {
          return whyCheck("why-evidence", type, options?.because, (report) => {
            const types = report.evidence.map((entry) => entry.type);
            return {
              actual: types,
              passed: types.includes(type),
              detail: `why evidence types=${JSON.stringify(types)}`
            };
          });
        }
      };
    };
    return {
      cid: cidExpectation,
      why: whyExpectation,
      async meta(id, expected) {
        return cidExpectation(id).meta(expected);
      },
      async prop(id, name, expected) {
        return cidExpectation(id).prop(name, expected);
      },
      scope(path) {
        const semantic = semanticOf({ scopePath: path });
        return {
          async toEqual(expected, options) {
            const t0 = nativeMonotonicNow();
            const api = getApi();
            if (api?.waitForScopePath) {
              const [head, ...rest] = path.split(".");
              const result = await api.waitForScopePath({ scopeId: head, path: rest.join("."), op: "eq", value: expected }, {
                timeoutMs: options?.timeoutMs ?? 5e3,
                intervalMs: options?.intervalMs ?? 100
              });
              const actual2 = readLatestScopePath(api, head, rest);
              return check({
                passed: result.ok,
                kind: "scope",
                actual: actual2,
                expected,
                because: result.ok ? void 0 : result.lastError ? `scope path ${path}: ${result.lastError}` : `scope path not found or mismatch: ${path}`,
                ...semantic ? { semantic } : {}
              }, t0);
            }
            const settled = await poll(async () => {
              try {
                return readScopePath(api, path);
              } catch {
                return sentinelMissing;
              }
            }, options?.timeoutMs ?? 5e3, options?.intervalMs ?? 100);
            const actual = settled === sentinelMissing ? void 0 : settled;
            return check({
              passed: settled !== sentinelMissing && deepEqual(actual, expected),
              kind: "scope",
              actual,
              expected,
              because: settled === sentinelMissing ? `scope path not found: ${path}` : void 0,
              ...semantic ? { semantic } : {}
            }, t0);
          }
        };
      },
      event(name) {
        return {
          async ended(options) {
            const t0 = nativeMonotonicNow();
            const api = getApi();
            const events = api?.queryEvents?.({ kind: name, limit: 50 }) ?? [];
            const wanted = options?.status;
            const match = events.find((event) => wanted ? event.status === wanted : true);
            return check({
              passed: Boolean(match),
              kind: "event",
              actual: match ?? null,
              expected: wanted ?? name,
              because: match ? void 0 : `no ${name} event${wanted ? ` with status ${wanted}` : ""}`
            }, t0);
          }
        };
      },
      snapshotPath(path) {
        return {
          async writtenAtStep(step) {
            const t0 = nativeMonotonicNow();
            const api = getApi();
            const snapshot = api?.getSnapshotAt?.(step);
            const found = findInSnapshot(snapshot, path);
            return check({
              passed: found.present,
              kind: "snapshot-path",
              actual: found.value,
              expected: `present at epoch ${step}`,
              because: found.present ? void 0 : `path ${path} not present at epoch ${step}`
            }, t0);
          }
        };
      }
    };
  }
  var sentinelMissing = /* @__PURE__ */ Symbol("scope-path-missing");
  function readLatestScopePath(api, scopeId, segments) {
    const latest = api?.getLatestSnapshotScopes?.();
    let current = latest?.[scopeId];
    for (const segment of segments) {
      if (current && typeof current === "object" && segment in current) {
        current = current[segment];
      } else {
        return current;
      }
    }
    return current;
  }
  function readScopePath(api, path) {
    if (!api)
      throw new Error("kernel-not-attached");
    const snapshot = api.getSnapshot();
    const [head, ...rest] = path.split(".");
    const scope = snapshot?.scopes?.[head];
    let current = scope;
    for (const segment of rest) {
      if (current && typeof current === "object" && segment in current) {
        current = current[segment];
      } else {
        throw new Error(`scope path not found: ${path}`);
      }
    }
    if (current === void 0)
      throw new Error(`scope path not found: ${path}`);
    return current;
  }
  async function poll(read, timeoutMs, intervalMs) {
    const deadline = nativeMonotonicNow() + timeoutMs;
    let value = read();
    while (nativeMonotonicNow() < deadline) {
      await nativeSleep(intervalMs);
      value = read();
      if (value !== sentinelMissing)
        return value;
    }
    return value;
  }
  function findInSnapshot(snapshot, path) {
    const segments = path.split(".");
    const walk = (root, keys) => {
      let current = root;
      for (const segment of keys) {
        if (current && typeof current === "object" && segment in current) {
          current = current[segment];
        } else {
          return { present: false, value: void 0 };
        }
      }
      return { present: current !== void 0, value: current };
    };
    const scoped = snapshot && typeof snapshot === "object" ? snapshot.scopes : void 0;
    const direct = walk(snapshot, segments);
    if (direct.present)
      return direct;
    if (scoped && scoped[segments[0]] !== void 0) {
      return walk(scoped[segments[0]], segments.slice(1));
    }
    return direct;
  }
  function resolveBySelector(api, id) {
    const numeric = Number(id);
    if (!Number.isNaN(numeric) && /^\d+$/.test(id)) {
      return api.inspectByCid?.(numeric);
    }
    const element = document.querySelector(`[data-cid="${escapeAttr(id)}"]`) ?? document.querySelector(`[data-testid="${escapeAttr(id)}"]`);
    return element ? api.inspectByElement?.(element) : void 0;
  }
  function deepEqual(a, b) {
    return JSON.stringify(a) === JSON.stringify(b);
  }

  // dist/real-input.js
  function getRealInput() {
    return globalThis.__fluxTestRealInput;
  }

  // dist/locator.js
  var LOCATOR_PROBE = /* @__PURE__ */ Symbol.for("flux-test.locator.probeNow");
  function getLocatorProbe(locator) {
    return locator[LOCATOR_PROBE];
  }
  function isElementVisible(element) {
    const style = element.ownerDocument.defaultView?.getComputedStyle(element);
    if (style && (style.display === "none" || style.visibility === "hidden"))
      return false;
    return element.checkVisibility?.() !== false;
  }
  function readElementInputValue(element) {
    if (element instanceof HTMLInputElement || element instanceof HTMLTextAreaElement || element instanceof HTMLSelectElement) {
      return element.value;
    }
    return element.getAttribute("value") ?? "";
  }
  function isElementEnabled(element) {
    if (element instanceof HTMLInputElement || element instanceof HTMLTextAreaElement || element instanceof HTMLSelectElement || element instanceof HTMLButtonElement) {
      return !element.disabled;
    }
    return true;
  }
  function realInput() {
    return getRealInput();
  }
  function ensureTrustedClickTarget(element) {
    if (typeof document === "undefined" || typeof document.elementFromPoint !== "function") {
      return;
    }
    const findScrollableAncestor = () => {
      let node = element.parentElement;
      while (node && node !== document.body) {
        const style = getComputedStyle(node);
        if (/(auto|scroll)/.test(style.overflowY) && node.scrollHeight > node.clientHeight) {
          return node;
        }
        node = node.parentElement;
      }
      return null;
    };
    for (let attempt = 0; attempt < 6; attempt += 1) {
      const rect = element.getBoundingClientRect();
      if (rect.width <= 0 || rect.height <= 0)
        return;
      const cover = document.elementFromPoint(Math.round(rect.x + rect.width / 2), Math.round(rect.y + rect.height / 2));
      if (cover && (cover === element || element.contains(cover)))
        return;
      const scrollable = findScrollableAncestor();
      if (cover && scrollable) {
        const coverRect = cover.getBoundingClientRect();
        const delta = Math.round(rect.bottom - coverRect.top + 8);
        if (Math.abs(delta) > 2) {
          scrollable.scrollBy(0, delta);
          continue;
        }
        return;
      }
      if (element instanceof HTMLElement) {
        element.scrollIntoView({ block: "center", inline: "center" });
      } else {
        return;
      }
    }
  }
  async function waitAnimationFrames(count) {
    if (typeof globalThis.requestAnimationFrame === "function") {
      for (let i = 0; i < count; i++) {
        await new Promise((resolve) => {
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
  async function centerOf(element) {
    const initialRect = element.getBoundingClientRect();
    const inViewport = initialRect.width > 0 && initialRect.height > 0 && initialRect.left >= 0 && initialRect.top >= 0 && initialRect.right <= window.innerWidth && initialRect.bottom <= window.innerHeight;
    let rect = initialRect;
    if (!inViewport) {
      element.scrollIntoView({
        block: "center",
        inline: "center",
        behavior: "instant"
      });
      await waitAnimationFrames(2);
      rect = element.getBoundingClientRect();
    }
    const x = Math.min(Math.max(rect.left + rect.width / 2, 1), window.innerWidth - 1);
    const y = Math.min(Math.max(rect.top + rect.height / 2, 1), window.innerHeight - 1);
    return { x, y };
  }
  function createLocator(getDoc, selector, options = {}, getApi = () => void 0) {
    const defaultTimeoutMs = () => options.timeoutMs ?? 5e3;
    const predicate = options.predicate;
    const matches = (element) => predicate ? predicate(element) : true;
    const queryAll = () => Array.from(getDoc().querySelectorAll(selector)).filter(matches);
    const queryOne = () => Array.from(getDoc().querySelectorAll(selector)).find(matches) ?? null;
    const retry = async (probe, timeoutMs) => {
      const deadline = nativeMonotonicNow() + timeoutMs;
      const explicitIntervalMs = options.intervalMs;
      let attempt = 0;
      let result = probe();
      while (result === null || result === false) {
        const remaining = deadline - nativeMonotonicNow();
        if (remaining <= 0)
          break;
        await nativeSleep(Math.min(nextPollIntervalMs(attempt++, explicitIntervalMs), remaining));
        result = probe();
      }
      if (result === null || result === false) {
        throw new Error(`locator timeout: ${selector} did not satisfy condition within ${timeoutMs}ms`);
      }
      return result;
    };
    const stabilityGate = async () => {
      const tracker = getApi()?.getStability;
      if (!tracker || tracker().stable)
        return;
      const deadline = nativeMonotonicNow() + 2e3;
      while (!tracker().stable && nativeMonotonicNow() < deadline) {
        await nativeSleep(10);
      }
    };
    const actionability = async (timeoutMs) => {
      return retry(() => {
        const element = queryOne();
        return element && isElementVisible(element) ? element : null;
      }, timeoutMs);
    };
    const fire = (element, type, init = { bubbles: true, cancelable: true }) => {
      return element.dispatchEvent(new MouseEvent(type, init));
    };
    const act = async (timeoutMs, perform) => {
      const element = await actionability(timeoutMs);
      await perform(element);
      await stabilityGate();
    };
    const locatorObj = {
      async click(opts) {
        await act(opts?.timeoutMs ?? defaultTimeoutMs(), async (element) => {
          const real = realInput();
          if (real) {
            for (let attempt = 0; attempt < 3; attempt += 1) {
              ensureTrustedClickTarget(element);
              const { x: x2, y: y2 } = await centerOf(element);
              let sawClick = false;
              let landed = false;
              const verify = (event) => {
                sawClick = true;
                const target = event.target;
                if (target === element || target instanceof Node && element.contains(target)) {
                  landed = true;
                }
              };
              document.addEventListener("click", verify, { capture: true, once: true });
              try {
                await real("input.click", { x: x2, y: y2 });
              } finally {
                document.removeEventListener("click", verify, true);
              }
              if (landed)
                return;
              if (!sawClick)
                return;
            }
            const { x, y } = await centerOf(element);
            await real("input.click", { x, y });
            return;
          }
          fire(element, "pointerover");
          fire(element, "mouseover");
          fire(element, "pointerdown");
          fire(element, "mousedown");
          fire(element, "pointerup");
          fire(element, "mouseup");
          if (element instanceof HTMLElement)
            element.click();
          else
            element.dispatchEvent(new MouseEvent("click", { bubbles: true, cancelable: true }));
        });
      },
      async dblclick(opts) {
        await act(opts?.timeoutMs ?? defaultTimeoutMs(), (element) => {
          fire(element, "dblclick");
        });
      },
      async fill(text, opts) {
        const timeoutMs = opts?.timeoutMs ?? defaultTimeoutMs();
        const element = await actionability(timeoutMs);
        if (!(element instanceof HTMLInputElement) && !(element instanceof HTMLTextAreaElement)) {
          throw new Error(`locator fill: element is not fillable: ${selector}`);
        }
        element.focus();
        const setter = Object.getOwnPropertyDescriptor(element instanceof HTMLInputElement ? HTMLInputElement.prototype : HTMLTextAreaElement.prototype, "value")?.set;
        setter?.call(element, text);
        element.dispatchEvent(new Event("input", { bubbles: true }));
        element.dispatchEvent(new Event("change", { bubbles: true }));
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
          element.dispatchEvent(new KeyboardEvent("keydown", { key: char, bubbles: true }));
          element.dispatchEvent(new Event("input", { bubbles: true }));
          element.dispatchEvent(new KeyboardEvent("keyup", { key: char, bubbles: true }));
        }
        await stabilityGate();
      },
      async press(key, opts) {
        await act(opts?.timeoutMs ?? defaultTimeoutMs(), (element) => {
          element.dispatchEvent(new KeyboardEvent("keydown", { key, bubbles: true, cancelable: true }));
          element.dispatchEvent(new KeyboardEvent("keypress", { key, bubbles: true }));
          element.dispatchEvent(new KeyboardEvent("keyup", { key, bubbles: true }));
        });
      },
      async hover(opts) {
        await act(opts?.timeoutMs ?? defaultTimeoutMs(), async (element) => {
          const real = realInput();
          if (real) {
            const { x, y } = await centerOf(element);
            await real("input.hover", { x, y });
            return;
          }
          fire(element, "pointerover");
          fire(element, "mouseover");
          fire(element, "pointerenter", { bubbles: false });
          fire(element, "mouseenter", { bubbles: false });
        });
      },
      async text(opts) {
        await retry(() => queryOne(), opts?.timeoutMs ?? defaultTimeoutMs());
        const element = queryOne();
        return element.innerText ?? element.textContent ?? "";
      },
      async innerHTML(opts) {
        await retry(() => queryOne() ? queryOne() : null, opts?.timeoutMs ?? defaultTimeoutMs());
        return queryOne().innerHTML;
      },
      async inputValue(opts) {
        await retry(() => queryOne() ? queryOne() : null, opts?.timeoutMs ?? defaultTimeoutMs());
        const element = queryOne();
        return element ? readElementInputValue(element) : "";
      },
      async attr(name, opts) {
        await retry(() => queryOne(), opts?.timeoutMs ?? defaultTimeoutMs());
        return queryOne()?.getAttribute(name) ?? null;
      },
      async isVisible(opts) {
        try {
          await retry(() => {
            const element = queryOne();
            return element && isElementVisible(element) ? element : null;
          }, opts?.timeoutMs ?? Math.min(defaultTimeoutMs(), 1e3));
          return true;
        } catch {
          return false;
        }
      },
      async isEnabled(opts) {
        try {
          await retry(() => queryOne(), opts?.timeoutMs ?? Math.min(defaultTimeoutMs(), 1e3));
          const element = queryOne();
          return element ? isElementEnabled(element) : false;
        } catch {
          return false;
        }
      },
      async count() {
        return queryAll().length;
      },
      nth(index) {
        return createIndexedLocator(getDoc, selector, index, options, getApi);
      },
      first() {
        return this.nth(0);
      },
      last() {
        return createIndexedLocator(getDoc, selector, -1, options, getApi);
      },
      locator(sub) {
        return createLocator(getDoc, `${selector} ${sub}`, { ...options, predicate: void 0 }, getApi);
      },
      async boundingBox(opts) {
        await retry(() => queryOne() ? queryOne() : null, opts?.timeoutMs ?? defaultTimeoutMs());
        const rect = queryOne().getBoundingClientRect();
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
        element.dispatchEvent(new Event("input", { bubbles: true }));
        element.dispatchEvent(new Event("change", { bubbles: true }));
        await stabilityGate();
      },
      async check(opts) {
        await setChecked(selector, opts?.timeoutMs ?? defaultTimeoutMs(), actionability, stabilityGate, true);
      },
      async uncheck(opts) {
        await setChecked(selector, opts?.timeoutMs ?? defaultTimeoutMs(), actionability, stabilityGate, false);
      },
      async waitFor(state, opts) {
        const timeoutMs = opts?.timeoutMs ?? defaultTimeoutMs();
        await retry(() => {
          const elements = queryAll();
          if (state === "attached") {
            return elements.length > 0 ? elements[0] : null;
          }
          if (state === "visible") {
            const element2 = elements[0];
            return element2 && isElementVisible(element2) ? element2 : null;
          }
          const element = elements[0];
          if (!element)
            return document.body;
          return !isElementVisible(element) ? document.body : null;
        }, timeoutMs);
      }
    };
    const probeApi = {
      queryOne,
      count: () => queryAll().length,
      isVisible: () => {
        const element = queryOne();
        return Boolean(element && isElementVisible(element));
      },
      readText: () => {
        const element = queryOne();
        if (!element)
          return { found: false, value: null };
        return {
          found: true,
          value: element.innerText ?? element.textContent ?? ""
        };
      },
      readAttr: (name) => {
        const element = queryOne();
        if (!element)
          return { found: false, value: null };
        return { found: true, value: element.getAttribute(name) };
      },
      readInputValue: () => {
        const element = queryOne();
        if (!element)
          return { found: false, value: null };
        return { found: true, value: readElementInputValue(element) };
      },
      readEnabled: () => {
        const element = queryOne();
        if (!element)
          return { found: false, value: null };
        return { found: true, value: isElementEnabled(element) };
      },
      intervalMs: options.intervalMs
    };
    locatorObj[LOCATOR_PROBE] = probeApi;
    return locatorObj;
  }
  function createIndexedLocator(getDoc, selector, index, options, getApi) {
    const basePredicate = options.predicate;
    const baseMatches = (element) => basePredicate ? basePredicate(element) : true;
    const indexedPredicate = (element) => {
      const filtered = Array.from(getDoc().querySelectorAll(selector)).filter(baseMatches);
      if (filtered.length === 0)
        return false;
      const resolved = index < 0 ? filtered.length + index : index;
      return filtered[resolved] === element;
    };
    return createLocator(getDoc, selector, { ...options, predicate: indexedPredicate }, getApi);
  }
  async function setChecked(selector, timeoutMs, actionability, stabilityGate, checked) {
    const element = await actionability(timeoutMs);
    if (!(element instanceof HTMLInputElement)) {
      throw new Error(`locator check: element is not checkable: ${selector}`);
    }
    element.checked = checked;
    element.dispatchEvent(new Event("input", { bubbles: true }));
    element.dispatchEvent(new Event("change", { bubbles: true }));
    await stabilityGate();
  }

  // dist/expect-web.js
  var WEB_ASSERT_DEFAULT_TIMEOUT_MS = 5e3;
  function buildTextProbe(probeApi, locator, match) {
    if (probeApi) {
      return () => {
        const res = probeApi.readText();
        if (!res.found)
          return { found: false, pass: false, actual: null };
        const text = res.value ?? "";
        return { found: true, pass: match(text), actual: text };
      };
    }
    return async () => {
      try {
        const text = await locator.text({ timeoutMs: 0 });
        return { found: true, pass: match(text), actual: text };
      } catch {
        return { found: false, pass: false, actual: null };
      }
    };
  }
  function buildEnabledProbe(probeApi, locator, expectDisabled) {
    if (probeApi) {
      return () => {
        const res = probeApi.readEnabled();
        if (!res.found)
          return { found: false, pass: false, actual: null };
        const enabled = Boolean(res.value);
        return { found: true, pass: expectDisabled ? !enabled : enabled, actual: enabled };
      };
    }
    return async () => {
      try {
        const enabled = await locator.isEnabled({ timeoutMs: 0 });
        return { found: true, pass: expectDisabled ? !enabled : enabled, actual: enabled };
      } catch {
        return { found: false, pass: false, actual: null };
      }
    };
  }
  function createWebExpect(notify) {
    return (locator) => buildExpectation(locator, false, notify);
  }
  function buildExpectation(locator, inverted, notify) {
    const probeApi = getLocatorProbe(locator);
    const assert = async (kind, expected, probe, options) => {
      const timeoutMs = options?.timeoutMs ?? WEB_ASSERT_DEFAULT_TIMEOUT_MS;
      const explicitIntervalMs = options?.intervalMs ?? probeApi?.intervalMs;
      const started = nativeMonotonicNow();
      const deadline = started + timeoutMs;
      let last = { found: false, pass: false, actual: void 0 };
      let attempt = 0;
      let done = false;
      do {
        last = await probe();
        if (last.found && last.pass !== inverted) {
          notify({
            passed: true,
            kind,
            actual: last.actual,
            expected,
            durationMs: nativeMonotonicNow() - started,
            channel: "expectWeb"
          });
          return;
        }
        const remaining = deadline - nativeMonotonicNow();
        if (remaining <= 0) {
          done = true;
        } else {
          await nativeSleep(Math.min(nextPollIntervalMs(attempt++, explicitIntervalMs), remaining));
        }
      } while (!done);
      notify({
        passed: false,
        kind,
        actual: last.actual,
        expected,
        durationMs: nativeMonotonicNow() - started,
        channel: "expectWeb"
      });
      const actualDesc = last.found ? describe(last.actual) : "null (element not found)";
      throw new Error(`web assertion failed (${inverted ? "not " : ""}${kind}) within ${timeoutMs}ms: expected ${describe(expected)}, last actual ${actualDesc}`);
    };
    const api = {
      not: void 0,
      async toBeVisible(options) {
        await assert("toBeVisible", "visible", probeApi ? () => {
          const visible = probeApi.isVisible();
          return { found: true, pass: visible, actual: visible };
        } : async () => {
          const visible = await locator.isVisible({ timeoutMs: 0 });
          return { found: true, pass: visible, actual: visible };
        }, options);
      },
      async toBeHidden(options) {
        await assert("toBeHidden", "hidden", probeApi ? () => {
          const visible = probeApi.isVisible();
          return { found: true, pass: !visible, actual: visible };
        } : async () => {
          const visible = await locator.isVisible({ timeoutMs: 0 });
          return { found: true, pass: !visible, actual: visible };
        }, options);
      },
      async toContainText(expected, options) {
        await assert("toContainText", expected, buildTextProbe(probeApi, locator, (text) => text.includes(expected)), options);
      },
      async toHaveText(expected, options) {
        await assert("toHaveText", expected, buildTextProbe(probeApi, locator, (text) => text.trim() === expected), options);
      },
      async toHaveAttribute(name, expected, options) {
        await assert(`toHaveAttribute(${name})`, expected, probeApi ? () => {
          const res = probeApi.readAttr(name);
          if (!res.found)
            return { found: false, pass: false, actual: null };
          const value = res.value;
          if (expected === void 0)
            return { found: true, pass: value !== null, actual: value };
          return { found: true, pass: value === expected, actual: value };
        } : async () => {
          try {
            const value = await locator.attr(name, { timeoutMs: 0 });
            if (expected === void 0)
              return { found: true, pass: value !== null, actual: value };
            return { found: true, pass: value === expected, actual: value };
          } catch {
            return { found: false, pass: false, actual: null };
          }
        }, options);
      },
      async toHaveValue(expected, options) {
        await assert("toHaveValue", expected, probeApi ? () => {
          const res = probeApi.readInputValue();
          if (!res.found)
            return { found: false, pass: false, actual: null };
          const value = res.value ?? "";
          return { found: true, pass: value === expected, actual: value };
        } : async () => {
          try {
            const value = await locator.inputValue({ timeoutMs: 0 });
            return { found: true, pass: value === expected, actual: value };
          } catch {
            return { found: false, pass: false, actual: null };
          }
        }, options);
      },
      async toHaveCount(expected, options) {
        await assert("toHaveCount", expected, probeApi ? () => {
          const count = probeApi.count();
          return { found: true, pass: count === expected, actual: count };
        } : async () => {
          const count = await locator.count();
          return { found: true, pass: count === expected, actual: count };
        }, options);
      },
      async toBeEnabled(options) {
        await assert("toBeEnabled", "enabled", buildEnabledProbe(probeApi, locator, false), options);
      },
      async toBeDisabled(options) {
        await assert("toBeDisabled", "disabled", buildEnabledProbe(probeApi, locator, true), options);
      }
    };
    api.not = {
      toBeVisible: (options) => buildExpectation(locator, true, notify).toBeVisible(options),
      toBeHidden: (options) => buildExpectation(locator, true, notify).toBeHidden(options),
      toContainText: (expected, options) => buildExpectation(locator, true, notify).toContainText(expected, options),
      toHaveText: (expected, options) => buildExpectation(locator, true, notify).toHaveText(expected, options),
      toHaveAttribute: (name, expected, options) => buildExpectation(locator, true, notify).toHaveAttribute(name, expected, options),
      toHaveValue: (expected, options) => buildExpectation(locator, true, notify).toHaveValue(expected, options),
      toHaveCount: (expected, options) => buildExpectation(locator, true, notify).toHaveCount(expected, options),
      toBeEnabled: (options) => buildExpectation(locator, true, notify).toBeEnabled(options),
      toBeDisabled: (options) => buildExpectation(locator, true, notify).toBeDisabled(options)
    };
    return api;
  }
  function describe(value) {
    if (typeof value === "string")
      return JSON.stringify(value.length > 120 ? `${value.slice(0, 120)}\u2026` : value);
    try {
      return JSON.stringify(value) ?? String(value);
    } catch {
      return String(value);
    }
  }

  // dist/expect-batch.js
  var ALLOWED_BATCH_KINDS = /* @__PURE__ */ new Set([
    "toBeVisible",
    "toBeHidden",
    "toContainText",
    "toHaveText",
    "toHaveAttribute",
    "toHaveValue",
    "toHaveCount",
    "toBeEnabled",
    "toBeDisabled"
  ]);
  function createExpectBatch(resolveLocator, notify) {
    return async (specs, options) => {
      for (const spec of specs) {
        if (!ALLOWED_BATCH_KINDS.has(spec.kind)) {
          throw new Error(`expectBatch: unsupported assertion kind "${String(spec.kind)}" (only the 9 read-only web assertions are allowed)`);
        }
      }
      const mode = options?.mode ?? "all";
      const throwOnFailure = options?.throwOnFailure ?? false;
      const results = [];
      let aborted = false;
      for (let i = 0; i < specs.length; i++) {
        const spec = specs[i];
        if (aborted) {
          results.push({
            index: i,
            selector: spec.selector,
            kind: spec.kind,
            ...spec.not ? { not: true } : {},
            passed: false,
            skipped: true,
            actual: void 0,
            ...spec.expected !== void 0 ? { expected: spec.expected } : {},
            durationMs: 0
          });
          continue;
        }
        let captured;
        const teeNotify = (entry) => {
          captured = entry;
          notify(entry);
        };
        const expectWeb = createWebExpect(teeNotify);
        const locator = resolveLocator(spec.selector);
        const base = expectWeb(locator);
        const target = spec.not ? base.not : base;
        const assertOpts = spec.timeoutMs !== void 0 ? { timeoutMs: spec.timeoutMs } : void 0;
        const started = nativeMonotonicNow();
        try {
          await invokeBatchAssertion(target, spec, assertOpts);
          results.push({
            index: i,
            selector: spec.selector,
            kind: spec.kind,
            ...spec.not ? { not: true } : {},
            passed: true,
            actual: captured?.actual,
            ...captured?.expected !== void 0 ? { expected: captured.expected } : {},
            durationMs: captured?.durationMs ?? nativeMonotonicNow() - started
          });
        } catch (err) {
          const message = err instanceof Error ? err.message : String(err);
          results.push({
            index: i,
            selector: spec.selector,
            kind: spec.kind,
            ...spec.not ? { not: true } : {},
            passed: false,
            actual: captured?.actual,
            ...captured?.expected !== void 0 ? { expected: captured.expected } : {},
            durationMs: captured?.durationMs ?? nativeMonotonicNow() - started,
            message
          });
          if (mode === "failFast") {
            aborted = true;
          }
        }
      }
      if (throwOnFailure) {
        const failures = results.filter((entry) => !entry.passed && !entry.skipped);
        if (failures.length > 0) {
          const summary = failures.map((f) => `[#${f.index} ${f.selector} ${f.not ? "not " : ""}${f.kind}] ${f.message ?? "failed"}`).join("; ");
          throw new Error(`expectBatch failed (${failures.length}/${results.length}): ${summary}`);
        }
      }
      return results;
    };
  }
  async function invokeBatchAssertion(target, spec, opts) {
    switch (spec.kind) {
      case "toBeVisible":
        await target.toBeVisible(opts);
        return;
      case "toBeHidden":
        await target.toBeHidden(opts);
        return;
      case "toContainText":
        await target.toContainText(String(spec.expected ?? ""), opts);
        return;
      case "toHaveText":
        await target.toHaveText(String(spec.expected ?? ""), opts);
        return;
      case "toHaveAttribute":
        await target.toHaveAttribute(spec.attribute ?? "", spec.expected === void 0 ? void 0 : String(spec.expected), opts);
        return;
      case "toHaveValue":
        await target.toHaveValue(String(spec.expected ?? ""), opts);
        return;
      case "toHaveCount":
        await target.toHaveCount(Number(spec.expected), opts);
        return;
      case "toBeEnabled":
        await target.toBeEnabled(opts);
        return;
      case "toBeDisabled":
        await target.toBeDisabled(opts);
        return;
    }
  }

  // dist/text-locator.js
  var IGNORED_TEXT_TAGS = /* @__PURE__ */ new Set(["SCRIPT", "STYLE", "NOSCRIPT", "TEMPLATE"]);
  function normalizeText(text) {
    return text.replace(/\s+/g, " ").trim();
  }
  function isIgnoredElement(element) {
    let current = element;
    while (current) {
      if (IGNORED_TEXT_TAGS.has(current.tagName.toUpperCase()))
        return true;
      current = current.parentElement;
    }
    return false;
  }
  function collectTextExcludingIgnored(node) {
    if (node.nodeType === 3)
      return node.nodeValue ?? "";
    if (node.nodeType !== 1)
      return "";
    const el = node;
    if (IGNORED_TEXT_TAGS.has(el.tagName.toUpperCase()))
      return "";
    let out = "";
    for (let child = el.firstChild; child; child = child.nextSibling) {
      out += collectTextExcludingIgnored(child);
    }
    return out;
  }
  function readElementText(element) {
    if (IGNORED_TEXT_TAGS.has(element.tagName.toUpperCase()))
      return "";
    return collectTextExcludingIgnored(element);
  }
  function matchesNormalized(normalized, matcher, exact) {
    if (matcher instanceof RegExp) {
      matcher.lastIndex = 0;
      return matcher.test(normalized);
    }
    const target = normalizeText(matcher);
    if (exact)
      return normalized === target;
    return normalized.toLowerCase().includes(target.toLowerCase());
  }
  function hasMatchingDescendant(element, matcher, exact) {
    for (let child = element.firstElementChild; child; child = child.nextElementSibling) {
      if (IGNORED_TEXT_TAGS.has(child.tagName.toUpperCase()))
        continue;
      const text = normalizeText(readElementText(child));
      if (matchesNormalized(text, matcher, exact))
        return true;
      if (hasMatchingDescendant(child, matcher, exact))
        return true;
    }
    return false;
  }
  function matchesTextElement(element, matcher, exact) {
    if (isIgnoredElement(element))
      return false;
    const text = normalizeText(readElementText(element));
    if (!matchesNormalized(text, matcher, exact))
      return false;
    return !hasMatchingDescendant(element, matcher, exact);
  }
  function createTextLocator(getDoc, text, options = {}, getApi = () => void 0) {
    const { exact = false, predicate: userPredicate, ...rest } = options;
    const predicate = (element) => {
      if (userPredicate && !userPredicate(element))
        return false;
      return matchesTextElement(element, text, exact);
    };
    return createLocator(getDoc, "body, body *", { ...rest, predicate }, getApi);
  }

  // dist/input.js
  var MODIFIERS = { Control: 2, Alt: 1, Meta: 4, Shift: 8 };
  function activeElement() {
    return typeof document !== "undefined" ? document.activeElement : null;
  }
  function isMac() {
    return typeof navigator !== "undefined" && /Mac|iPhone|iPad/.test(navigator.platform ?? navigator.userAgent);
  }
  function resolveChord(chord) {
    const parts = chord.split("+");
    const key = parts[parts.length - 1] ?? chord;
    let modifiers = 0;
    for (const part of parts.slice(0, -1)) {
      const resolved = part === "ControlOrMeta" ? isMac() ? "Meta" : "Control" : part;
      modifiers |= MODIFIERS[resolved] ?? 0;
    }
    return { modifiers, key };
  }
  function dispatchKey(target, type, key) {
    target?.dispatchEvent(new KeyboardEvent(type, { key, bubbles: true, cancelable: true }));
  }
  function createKeyboard() {
    let lastSynthetic = false;
    const api = {
      async press(chord) {
        const { modifiers, key } = resolveChord(chord);
        const real = getRealInput();
        if (real) {
          await real("input.key", { key, modifiers });
          return;
        }
        lastSynthetic = true;
        const target = activeElement();
        dispatchKey(target, "keydown", key);
        dispatchKey(target, "keypress", key);
        dispatchKey(target, "keyup", key);
      },
      async type(text) {
        const target = activeElement();
        if (target instanceof HTMLInputElement || target instanceof HTMLTextAreaElement) {
          target.value += text;
          target.dispatchEvent(new Event("input", { bubbles: true }));
        } else {
          for (const char of text)
            dispatchKey(target, "keypress", char);
        }
      },
      async down(key) {
        const real = getRealInput();
        if (real) {
          const { modifiers, key: resolved } = resolveChord(key);
          await real("input.key", { key: resolved, modifiers, type: "down" });
          return;
        }
        lastSynthetic = true;
        dispatchKey(activeElement(), "keydown", key);
      },
      async up(key) {
        const real = getRealInput();
        if (real) {
          const { modifiers, key: resolved } = resolveChord(key);
          await real("input.key", { key: resolved, modifiers, type: "up" });
          return;
        }
        lastSynthetic = true;
        dispatchKey(activeElement(), "keyup", key);
      },
      get lastSynthetic() {
        return lastSynthetic;
      }
    };
    return api;
  }
  function createMouse() {
    const real = () => getRealInput();
    return {
      async move(x, y) {
        const r = real();
        if (r) {
          await r("input.move", { x, y });
          return;
        }
        if (typeof document !== "undefined") {
          const target = document.elementFromPoint(x, y);
          target?.dispatchEvent(new MouseEvent("mousemove", { bubbles: true, clientX: x, clientY: y }));
        }
      },
      async down() {
        const r = real();
        if (r) {
          await r("input.mousedown", {});
          return;
        }
        if (typeof document !== "undefined") {
          const target = document.activeElement ?? document.body;
          target.dispatchEvent(new MouseEvent("mousedown", { bubbles: true }));
        }
      },
      async up() {
        const r = real();
        if (r) {
          await r("input.mouseup", {});
          return;
        }
        if (typeof document !== "undefined") {
          const target = document.activeElement ?? document.body;
          target.dispatchEvent(new MouseEvent("mouseup", { bubbles: true }));
        }
      },
      async click(x, y, options) {
        const r = real();
        if (r) {
          await r("input.click", { x, y, button: options?.button });
          return;
        }
        const target = typeof document !== "undefined" ? document.elementFromPoint(x, y) : null;
        if (target instanceof HTMLElement)
          target.click();
      },
      async wheel(deltaX, deltaY) {
        const r = real();
        if (r) {
          await r("input.wheel", { deltaX, deltaY });
          return;
        }
        window.scrollBy(deltaX, deltaY);
      }
    };
  }

  // dist/roles.js
  function buildRoleSelector(role, level) {
    if (role === "heading") {
      const tags = level ? [`h${level}`] : ["h1", "h2", "h3", "h4", "h5", "h6"];
      return [`[role="heading"]`, ...tags].join(",");
    }
    if (role === "button") {
      return `[role="button"],button,input[type="button"],input[type="submit"],input[type="reset"]`;
    }
    if (role === "checkbox") {
      return `[role="checkbox"],input[type="checkbox"]`;
    }
    if (role === "textbox") {
      return `[role="textbox"],input[type="text"],textarea`;
    }
    return `[role="${role}"]`;
  }
  function matchesAccessibleName(element, matcher) {
    const name = accessibleName(element);
    if (typeof matcher === "string")
      return name.trim().toLowerCase() === matcher.trim().toLowerCase();
    return matcher.test(name);
  }
  function accessibleName(element) {
    const labelledby = element.getAttribute("aria-labelledby");
    if (labelledby) {
      const parts = labelledby.split(/\s+/).map((id) => element.ownerDocument.getElementById(id)?.textContent ?? "").filter(Boolean);
      if (parts.length > 0)
        return parts.join(" ");
    }
    const label = element.getAttribute("aria-label");
    if (label)
      return label;
    return element.textContent ?? "";
  }
  function createRoleLocator(getDoc, selector, name, options) {
    return createLocator(getDoc, selector, { ...options, predicate: (element) => matchesAccessibleName(element, name) });
  }

  // dist/ft.js
  function requireKernel(api) {
    if (!api) {
      throw new Error("kernel-not-attached: page has no __NOP_DEBUGGER_API__; enable exposeAutomationApi or install the debugger kernel");
    }
    return api;
  }
  function readKernelTestPolicy(win = {}) {
    const raw = win.__FLUX_TEST_KERNEL_POLICY__;
    return {
      animationPolicy: raw?.animationPolicy === "finish-immediately" ? "finish-immediately" : "auto",
      timerPolicy: raw?.timerPolicy === "guarded" ? "guarded" : "native"
    };
  }
  function createKernelTestModeView(win) {
    return {
      get policy() {
        return readKernelTestPolicy(win);
      },
      surfaceTrace() {
        return Array.isArray(win.__FLUX_SURFACE_TRACE__) ? [...win.__FLUX_SURFACE_TRACE__] : [];
      },
      timerTrace() {
        return Array.isArray(win.__FLUX_TIMER_TRACE__) ? [...win.__FLUX_TIMER_TRACE__] : [];
      },
      animationScrubs() {
        return Number(win.__fluxAnimFinish?.scrubbed?.count ?? 0);
      }
    };
  }
  function waitForViaApi(api, predicate, options) {
    const kernel = requireKernel(api);
    if (!kernel.waitFor) {
      return Promise.resolve({
        ok: false,
        attempts: 0,
        durationMs: 0,
        lastError: "kernel waitFor not wired"
      });
    }
    return kernel.waitFor(predicate, options);
  }
  function requireRealInputBridge(feature) {
    const real = globalThis.__fluxTestRealInput;
    if (!real) {
      throw new Error(`${feature}: real-input bridge unavailable (gateway not connected)`);
    }
    return real;
  }
  function buildFtGlobal(getApi) {
    const api = getApi();
    const resolveByTestId = (testId) => document.querySelector(`[data-testid="${escapeAttr(testId)}"]`);
    const ft = {
      async goto(url) {
        window.location.href = url;
      },
      async reload() {
        window.location.reload();
      },
      byCid(id) {
        const kernel = requireKernel(api);
        if (typeof id === "number") {
          return kernel.inspectByCid?.(id);
        }
        const element = document.querySelector(`[data-cid="${escapeAttr(String(id))}"]`) ?? resolveByTestId(String(id));
        if (!element)
          return void 0;
        return kernel.inspectByElement?.(element);
      },
      async evalNode(cid, expression) {
        const kernel = requireKernel(api);
        const evaluate = kernel.evaluateNodeExpression;
        if (!evaluate) {
          throw new Error("kernel-not-attached: evaluateNodeExpression not wired");
        }
        let numericCid;
        if (typeof cid === "number") {
          numericCid = cid;
        } else {
          const inspect = ft.byCid(cid);
          if (!inspect || typeof inspect.cid !== "number") {
            throw new Error(`kernel-not-attached: no cid resolved for ${cid}`);
          }
          numericCid = inspect.cid;
        }
        const result = await evaluate({ cid: numericCid, expression });
        if (!result || result.ok === false) {
          throw new Error(result?.error ?? `expression evaluation failed: ${expression}`);
        }
        return result.value;
      },
      async dispatch(cid, action) {
        const kernel = requireKernel(api);
        const inspect = ft.byCid(cid);
        if (!inspect)
          throw new Error(`kernel-not-attached: no cid ${cid}`);
        return kernel.dispatch?.(action, { cid: inspect.cid });
      },
      async waitFor(predicate, options) {
        return waitForViaApi(api, predicate, options);
      },
      scope(path) {
        const kernel = requireKernel(api);
        const snapshot = kernel.getSnapshot();
        if (!snapshot)
          throw new Error("kernel-not-attached: no snapshot available");
        const segments = path.split(".");
        let current = snapshot;
        for (const segment of segments) {
          if (current && typeof current === "object" && segment in current) {
            current = current[segment];
          } else {
            const scopes = snapshot.scopes ?? {};
            current = scopes[segment];
            if (current === void 0) {
              throw new Error(`kernel-not-attached: scope path not found: ${path}`);
            }
          }
        }
        return current;
      },
      snapshotAt(epoch) {
        const kernel = requireKernel(api);
        if (!kernel.getSnapshotAt)
          throw new Error("kernel-not-attached: snapshot collector not wired");
        return kernel.getSnapshotAt(epoch);
      },
      async evaluate(expression) {
        const compile = (body) => (
          // eslint-disable-next-line no-new-func -- 同上
          new Function(body)
        );
        try {
          return compile(`return (${expression});`)();
        } catch (err) {
          if (!(err instanceof SyntaxError))
            throw err;
          return compile(`return (() => {
${expression}
})();`)();
        }
      },
      async screenshot(options) {
        const kernel = requireKernel(api);
        if (!kernel.screenshot)
          throw new Error("kernel-not-attached: capture channel not wired");
        const result = await kernel.screenshot(options);
        const exportEnabled = globalThis.__FLUX_TEST_EXPORT_SCREENSHOTS__ === true;
        const tag = typeof options?.tag === "string" ? options.tag : void 0;
        if (exportEnabled && tag !== void 0) {
          const captureId = result && typeof result === "object" && "id" in result && typeof result.id === "string" ? result.id : void 0;
          await requireRealInputBridge("screenshot")("bridge.saveScreenshot", {
            tag,
            ...captureId ? { id: captureId } : {},
            ...options?.fullPage === true ? { fullPage: true } : {}
          });
        }
        return result;
      },
      async expectVisualSnapshot(tag, options) {
        const visual = globalThis.__FLUX_TEST_VISUAL__;
        const mode = visual?.mode;
        if (mode !== "write" && mode !== "compare") {
          const skipped = {
            passed: true,
            kind: "expectVisualSnapshot",
            actual: "skipped",
            expected: tag,
            because: "visual mode none \u2014 no capture IO"
          };
          notifyAssertSafe(skipped);
          return skipped;
        }
        const started = monotonicNow();
        let thrown;
        let result;
        try {
          result = await requireRealInputBridge("expectVisualSnapshot")("bridge.visualExpect", {
            tag,
            ...options?.fullPage === true ? { fullPage: true } : {},
            ...options?.threshold !== void 0 ? { threshold: options.threshold } : {},
            ...options?.maxDiffRatio !== void 0 ? { maxDiffRatio: options.maxDiffRatio } : {},
            ...options?.ignoreRegions?.length ? { ignoreRegions: options.ignoreRegions } : {}
          });
        } catch (err) {
          thrown = err instanceof Error ? err : new Error(String(err), { cause: err });
        }
        const durationMs = monotonicNow() - started;
        if (thrown) {
          const message = thrown instanceof Error ? thrown.message : String(thrown);
          const failed = {
            passed: false,
            kind: "expectVisualSnapshot",
            actual: mode === "write" ? "write-failed" : `diffRatio>max (mode=compare)`,
            expected: tag,
            because: message,
            durationMs
          };
          notifyAssertSafe(failed);
          throw new Error(`expectVisualSnapshot(${tag}) failed: ${message}`);
        }
        const check = {
          passed: true,
          kind: "expectVisualSnapshot",
          actual: mode === "write" ? `baseline written: ${String(result?.path ?? "")}` : `diffRatio=${String(result?.diffRatio ?? "0")}`,
          expected: tag,
          durationMs
        };
        notifyAssertSafe(check);
        return check;
      },
      expect: createExpect(getApi, notifyAssertSafe),
      expectWeb: createWebExpect(notifyAssertSafe),
      expectBatch: createExpectBatch((selector) => createLocator(() => document, selector, void 0, getApi), notifyAssertSafe),
      async test(name, fn) {
        notifyTestEventSafe({ phase: "start", title: name });
        const started = monotonicNow();
        let thrown;
        try {
          await fn();
        } catch (err) {
          thrown = err;
        }
        notifyTestEventSafe({
          phase: "end",
          title: name,
          status: thrown ? "failed" : "passed",
          durationMs: monotonicNow() - started,
          ...thrown ? { error: toErrorShape(thrown) } : {}
        });
        if (thrown)
          throw thrown;
      },
      locator(selector, options) {
        return createLocator(() => document, selector, options, getApi);
      },
      getByTestId(testId, options) {
        return createLocator(() => document, `[data-testid="${testId}"]`, options, getApi);
      },
      getByText(text, options) {
        return createTextLocator(() => document, text, options, getApi);
      },
      getByRole(role, options) {
        const selector = buildRoleSelector(role, options?.level);
        if (options?.name === void 0) {
          return createLocator(() => document, selector, {}, getApi);
        }
        return createRoleLocator(() => document, selector, options.name, {});
      },
      keyboard: createKeyboard(),
      mouse: createMouse(),
      async setViewportSize(width, height) {
        await requireRealInputBridge("viewport")("emulation.viewport", { width, height });
      },
      async addInitScript(source) {
        const real = requireRealInputBridge("addInitScript");
        await real("bridge.addInitScript", { source });
        await this.evaluate(source);
      },
      async grantPermissions(permissions) {
        await requireRealInputBridge("grantPermissions")("bridge.grantPermissions", { permissions });
      },
      async waitForDownload(trigger) {
        const real = requireRealInputBridge("waitForDownload");
        await real("bridge.armDownload", {});
        if (trigger)
          await trigger();
        const result = await real("bridge.waitForDownload", {});
        return { suggestedFilename: String(result.suggestedFilename ?? "") };
      },
      async setInputFiles(selector, files) {
        const real = requireRealInputBridge("setInputFiles");
        const list = Array.isArray(files) ? files : [files];
        const payloads = list.map((file) => {
          if (typeof file === "string")
            return { path: file };
          const bytes = file.buffer instanceof Uint8Array ? file.buffer : Uint8Array.from(file.buffer);
          let binary = "";
          for (const byte of bytes)
            binary += String.fromCharCode(byte);
          return { name: file.name, mimeType: file.mimeType ?? "", bufferBase64: btoa(binary) };
        });
        await real("bridge.setInputFiles", { selector, files: payloads });
      },
      async setTimezone(timezoneId) {
        await requireRealInputBridge("setTimezone")("bridge.setTimezoneOverride", { timezoneId });
      },
      touchscreen: {
        async tap(x, y) {
          await requireRealInputBridge("touchscreen.tap")("input.touch.tap", { x, y });
        },
        async drag(from, to, options) {
          await requireRealInputBridge("touchscreen.drag")("input.touch.drag", {
            from,
            to,
            steps: options?.steps ?? 8
          });
        }
      },
      axe: {
        async run(options) {
          const result = await requireRealInputBridge("axe.run")("bridge.axeRun", {
            withTags: options?.withTags,
            withRules: options?.withRules
          });
          return {
            violations: Array.isArray(result.violations) ? result.violations : [],
            passes: Number(result.passes ?? 0),
            incomplete: Number(result.incomplete ?? 0),
            inapplicable: Number(result.inapplicable ?? 0)
          };
        }
      },
      clock: {
        async setFixedTime(time) {
          const real = requireRealInputBridge("clock.setFixedTime");
          const epochMs = typeof time === "number" ? time : typeof time === "string" ? Date.parse(time) : time.getTime();
          if (!Number.isFinite(epochMs))
            throw new Error(`clock.setFixedTime: cannot resolve time ${String(time)}`);
          await real("bridge.clockSetFixedTime", { epochMs });
        },
        async restore() {
          await requireRealInputBridge("clock.restore")("bridge.clockRestore", {});
        }
      },
      testMode: createKernelTestModeView(typeof window !== "undefined" ? window : globalThis),
      errors() {
        const kernel = requireKernel(api);
        const latest = kernel.getLatestErrors?.() ?? [];
        return latest.map((event) => ({
          kind: String(event.kind ?? "error"),
          message: String(event.message ?? event.summary ?? "")
        }));
      },
      kernel: {
        attached: Boolean(api),
        controllerId: api?.controllerId,
        sessionId: api?.sessionId
      }
    };
    return ft;
  }
  function notifyAssertSafe(result) {
    try {
      const notify = globalThis.__fluxTestNotifyAssert;
      notify?.(result);
    } catch {
    }
  }
  function notifyTestEventSafe(payload) {
    try {
      const notify = globalThis.__fluxTestNotifyTestEvent;
      notify?.(payload);
    } catch {
    }
  }
  function toErrorShape(err) {
    if (err instanceof Error)
      return { message: err.message, stack: err.stack };
    return { message: String(err) };
  }

  // dist/error-recorder.js
  function stringifyArg(arg) {
    if (typeof arg === "string")
      return arg;
    if (arg instanceof Error)
      return `${arg.name}: ${arg.message}`;
    const seen = /* @__PURE__ */ new WeakSet();
    const json = JSON.stringify(arg, (_key, value) => {
      if (typeof value === "object" && value !== null) {
        if (seen.has(value))
          return "[Circular]";
        seen.add(value);
      }
      return value;
    });
    return json ?? String(arg);
  }
  function installErrorRecorder(target = window) {
    if (typeof target === "undefined" || target.__FLUX_TEST_ERRORS_INSTALLED__) {
      return;
    }
    target.__FLUX_TEST_ERRORS_INSTALLED__ = true;
    const errors = [];
    target.__FLUX_TEST_ERRORS__ = errors;
    const originalError = target.console.error.bind(target.console);
    target.console.error = (...args) => {
      errors.push({ type: "console.error", message: args.map(stringifyArg).join(" ") });
      originalError(...args);
    };
    target.addEventListener("error", (event) => {
      const errorEvent = event;
      errors.push({
        type: "uncaught-error",
        message: errorEvent.message || stringifyArg(errorEvent.error),
        ...errorEvent.error instanceof Error && errorEvent.error.stack ? { stack: errorEvent.error.stack } : {}
      });
    });
    target.addEventListener("unhandledrejection", (event) => {
      const reason = event.reason;
      errors.push({
        type: "unhandled-rejection",
        message: stringifyArg(reason),
        ...reason instanceof Error && reason.stack ? { stack: reason.stack } : {}
      });
    });
  }
  function collectUnignoredErrors(errors, ignore) {
    return ignore ? errors.filter((entry) => !ignore(entry)) : [...errors];
  }

  // dist/kernel.js
  var gatewaySocket = null;
  var logTimer = null;
  var LOG_EMIT_MAX_PER_TICK = 20;
  var DETAIL_CAP = 2e3;
  var RESULT_CAP = 4e3;
  function capDetail(detail) {
    if (typeof detail !== "string" || detail.length === 0)
      return {};
    return { detail: detail.slice(0, DETAIL_CAP) };
  }
  function serializeExported(exported) {
    if (exported === void 0 || exported === null)
      return {};
    let text;
    try {
      text = JSON.stringify(exported) ?? String(exported);
    } catch {
      return { result: String(exported).slice(0, RESULT_CAP), resultTruncated: false };
    }
    if (text.length <= RESULT_CAP)
      return { result: text };
    return { result: text.slice(0, RESULT_CAP), resultTruncated: true };
  }
  function collectLogBatch(events, lastSeq, max = LOG_EMIT_MAX_PER_TICK) {
    const fresh = events.filter((event) => event.seq > lastSeq);
    if (fresh.length === 0) {
      return { entries: [], dropped: 0, nextSeq: lastSeq };
    }
    const nextSeq = Math.max(...events.map((event) => event.seq));
    if (fresh.length > max) {
      return { entries: fresh.slice(fresh.length - max), dropped: fresh.length - max, nextSeq };
    }
    return { entries: fresh, dropped: 0, nextSeq };
  }
  function startLogEmit(api) {
    if (logTimer)
      return;
    let lastSeq = 0;
    let lateAttachReported = false;
    logTimer = nativeSetInterval(() => {
      if (!gatewaySocket || gatewaySocket.readyState !== WebSocket.OPEN)
        return;
      if (!lateAttachReported && api()) {
        lateAttachReported = true;
        try {
          gatewaySocket.send(JSON.stringify({
            event: "test.result",
            payload: { phase: "attach", attached: true, gatewayConnected: true }
          }));
        } catch {
        }
      }
      try {
        const raw = api()?.queryEvents?.();
        if (!raw || raw.length === 0)
          return;
        const events = raw.map((event) => ({
          seq: event.id,
          kind: String(event.kind),
          summary: String(event.summary),
          ...event.parentEventId !== void 0 ? { parentId: event.parentEventId } : {},
          ...event.durationMs !== void 0 ? { durationMs: event.durationMs } : {},
          ...event.nodeId !== void 0 ? { nodeId: event.nodeId } : {},
          ...event.actionType !== void 0 ? { actionType: event.actionType } : {},
          ...event.rendererType !== void 0 ? { rendererType: event.rendererType } : {},
          ...event.path !== void 0 ? { path: event.path } : {},
          ...capDetail(event.detail),
          ...serializeExported(event.exportedData)
        }));
        const batch = collectLogBatch(events, lastSeq);
        if (batch.entries.length === 0)
          return;
        lastSeq = batch.nextSeq;
        gatewaySocket.send(JSON.stringify({
          event: "log.emit",
          payload: { entries: batch.entries, dropped: batch.dropped }
        }));
      } catch {
      }
    }, 1e3);
  }
  function buildGatewayUrl(port, targetId, token) {
    const params = new URLSearchParams({ targetId });
    if (token)
      params.set("token", token);
    return `ws://127.0.0.1:${port}/gateway?${params.toString()}`;
  }
  function connectGateway(port, targetId, controllerId, attached, token) {
    try {
      gatewaySocket = new WebSocket(buildGatewayUrl(port, targetId, token));
      gatewaySocket.addEventListener("open", () => {
        gatewaySocket?.send(JSON.stringify({ event: "session.attach", payload: { targetId, controllerId } }));
        gatewaySocket?.send(JSON.stringify({
          event: "test.result",
          payload: { phase: "attach", attached, gatewayConnected: true }
        }));
      });
      return true;
    } catch {
      gatewaySocket = null;
      return false;
    }
  }
  function notifyAssert(result) {
    notifyEvent("assert.result", result);
  }
  function notifyEvent(event, payload) {
    if (gatewaySocket && gatewaySocket.readyState === WebSocket.OPEN) {
      gatewaySocket.send(JSON.stringify({ event, payload }));
    }
  }
  var mutationArmed = false;
  var mutationTimer = null;
  function armMutationNotify() {
    if (mutationArmed || typeof document === "undefined")
      return;
    mutationArmed = true;
    const observer = new MutationObserver(() => {
      if (mutationTimer)
        return;
      mutationTimer = nativeSetTimeout(() => {
        mutationTimer = null;
        notifyEvent("dom.mutated", { at: nativeDateNow() });
      }, 150);
    });
    observer.observe(document.documentElement, {
      subtree: true,
      childList: true,
      attributes: true,
      characterData: true
    });
  }
  function toAssertResultPayload(check) {
    const payload = {
      channel: check.channel ?? "expect",
      assertion: check.kind,
      passed: check.passed
    };
    if (check.expected !== void 0)
      payload.expected = summarize(check.expected);
    if (check.actual !== void 0)
      payload.actual = summarize(check.actual);
    if (check.durationMs !== void 0)
      payload.durationMs = check.durationMs;
    if (check.because !== void 0)
      payload.message = check.because;
    if (check.semantic !== void 0)
      payload.semantic = check.semantic;
    return payload;
  }
  function summarize(value) {
    if (typeof value === "string")
      return value;
    try {
      return JSON.stringify(value) ?? String(value);
    } catch {
      return String(value);
    }
  }
  function installFt(options = {}) {
    if (typeof window === "undefined") {
      return Promise.reject(new Error("installFt must run in a browser page"));
    }
    const getApi = () => window.__NOP_DEBUGGER_API__;
    const deadline = nativeMonotonicNow() + (options.waitForKernelMs ?? 0);
    const install = () => {
      const testModePolicy = readKernelTestPolicy(window);
      installErrorRecorder();
      const api = getApi();
      globalThis.__fluxTestNotifyAssert = (check) => notifyAssert(toAssertResultPayload(check));
      globalThis.__fluxTestNotifyTestEvent = (payload) => notifyEvent("test.result", payload);
      window.__FLUX_FT__ = buildFtGlobal(getApi);
      return {
        attached: Boolean(api),
        controllerId: api?.controllerId,
        sessionId: api?.sessionId,
        gatewayConnected: false,
        testModePolicy
      };
    };
    const waitForKernel = async () => {
      while (!getApi() && nativeMonotonicNow() < deadline) {
        await nativeSleep(100);
      }
      const result = install();
      if (options.gateway && window.__FLUX_TEST_GATEWAY_PORT__) {
        const targetId = window.__FLUX_TEST_TARGET_ID__ ?? "unknown";
        result.gatewayConnected = connectGateway(window.__FLUX_TEST_GATEWAY_PORT__, targetId, result.controllerId ?? "no-kernel", result.attached, window.__FLUX_TEST_GATEWAY_TOKEN__);
        if (result.gatewayConnected) {
          startLogEmit(getApi);
          if (window.__FLUX_TEST_CAPTURE_MUTATIONS__)
            armMutationNotify();
          let nextId = 1;
          window.__fluxTestRealInput = async (method, params) => {
            const socket = gatewaySocket;
            if (!socket)
              throw new Error("gateway not open");
            if (socket.readyState !== WebSocket.OPEN) {
              await new Promise((resolve, reject) => {
                const timer = nativeSetTimeout(() => reject(new Error("gateway open timeout")), 5e3);
                socket.addEventListener("open", () => {
                  nativeClearTimeout(timer);
                  resolve();
                }, { once: true });
                socket.addEventListener("close", () => {
                  nativeClearTimeout(timer);
                  reject(new Error("gateway closed during connect"));
                }, { once: true });
              });
            }
            const id = nextId++;
            socket.send(JSON.stringify({ id, method, params }));
            return await new Promise((resolve, reject) => {
              const timer = nativeSetTimeout(() => reject(new Error("real-input timeout")), method.startsWith("bridge.") ? 3e4 : 5e3);
              const onMessage = (event) => {
                const msg = JSON.parse(String(event.data));
                if (msg.id !== id)
                  return;
                nativeClearTimeout(timer);
                socket.removeEventListener("message", onMessage);
                if (msg.error)
                  reject(new Error(msg.error.message));
                else
                  resolve(msg.result ?? {});
              };
              socket.addEventListener("message", onMessage);
            });
          };
        }
      }
      return result;
    };
    return waitForKernel();
  }
  function getFt() {
    if (typeof window === "undefined" || !window.__FLUX_FT__) {
      throw new Error("kernel-not-attached: installFt() must run before using ft");
    }
    return window.__FLUX_FT__;
  }
  return __toCommonJS(index_exports);
})();
