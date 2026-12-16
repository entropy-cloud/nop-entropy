export {
  installFt,
  getFt,
  notifyAssert,
  notifyEvent,
  toAssertResultPayload,
  collectLogBatch,
  armMutationNotify,
  type KernelAttachResult,
  type KernelEventView,
} from './kernel.js';
export { buildFtGlobal, requireKernel } from './ft.js';
export { createExpect } from './expect.js';
export { createWebExpect, WEB_ASSERT_DEFAULT_TIMEOUT_MS } from './expect-web.js';
export { createLocator } from './locator.js';
export { createKeyboard, createMouse } from './input.js';
export {
  buildRoleSelector,
  createRoleLocator,
  matchesAccessibleName,
  accessibleName,
} from './roles.js';
export { getRealInput, type RealInputFn } from './real-input.js';
export { expectNoPageErrors } from './helpers.js';
export {
  installErrorRecorder,
  collectUnignoredErrors,
  type RecordedBrowserError,
} from './error-recorder.js';
export type {
  AssertCheck,
  AssertSemantic,
  WhySemanticView,
  AssertResultPayload,
  TestCasePayload,
  DebuggerApiView,
  DebugEventView,
  EventExpectation,
  ExpectApi,
  FtGlobal,
  FluxTestFilePayload,
  InspectResultView,
  SchemaFrameView,
  ScreenshotOptions,
  Locator,
  LocatorOptions,
  TextLocatorOptions,
  BatchAssertionKind,
  BatchAssertionSpec,
  BatchAssertionResult,
  SnapshotPathExpectation,
  ScopeExpectation,
  BoundingBox,
  KeyboardApi,
  MouseApi,
  TouchscreenApi,
  AxeApi,
  AxeRunSummary,
  AxeViolationSummary,
  ClockApi,
  WebExpectApi,
  WebLocatorExpectation,
  WaitForPredicate,
  WaitForResult,
  WhyReportView,
} from './types.js';
