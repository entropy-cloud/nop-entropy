import type { DebuggerApiView, Locator, TextLocatorOptions } from './types.js';
import { createLocator } from './locator.js';

type DocGetter = () => Document;

const IGNORED_TEXT_TAGS = new Set(['SCRIPT', 'STYLE', 'NOSCRIPT', 'TEMPLATE']);

function normalizeText(text: string): string {
  return text.replace(/\s+/g, ' ').trim();
}

function isIgnoredElement(element: Element): boolean {
  let current: Element | null = element;
  while (current) {
    if (IGNORED_TEXT_TAGS.has(current.tagName.toUpperCase())) return true;
    current = current.parentElement;
  }
  return false;
}

function collectTextExcludingIgnored(node: Node): string {
  if (node.nodeType === 3) return node.nodeValue ?? '';
  if (node.nodeType !== 1) return '';
  const el = node as Element;
  if (IGNORED_TEXT_TAGS.has(el.tagName.toUpperCase())) return '';
  let out = '';
  for (let child = el.firstChild; child; child = child.nextSibling) {
    out += collectTextExcludingIgnored(child);
  }
  return out;
}

function readElementText(element: Element): string {
  if (IGNORED_TEXT_TAGS.has(element.tagName.toUpperCase())) return '';
  return collectTextExcludingIgnored(element);
}

function matchesNormalized(normalized: string, matcher: string | RegExp, exact: boolean): boolean {
  if (matcher instanceof RegExp) {
    matcher.lastIndex = 0;
    return matcher.test(normalized);
  }
  const target = normalizeText(matcher);
  if (exact) return normalized === target;
  return normalized.toLowerCase().includes(target.toLowerCase());
}

function hasMatchingDescendant(
  element: Element,
  matcher: string | RegExp,
  exact: boolean,
): boolean {
  for (let child = element.firstElementChild; child; child = child.nextElementSibling) {
    if (IGNORED_TEXT_TAGS.has(child.tagName.toUpperCase())) continue;
    const text = normalizeText(readElementText(child));
    if (matchesNormalized(text, matcher, exact)) return true;
    if (hasMatchingDescendant(child, matcher, exact)) return true;
  }
  return false;
}

function matchesTextElement(
  element: Element,
  matcher: string | RegExp,
  exact: boolean,
): boolean {
  if (isIgnoredElement(element)) return false;
  const text = normalizeText(readElementText(element));
  if (!matchesNormalized(text, matcher, exact)) return false;
  return !hasMatchingDescendant(element, matcher, exact);
}

export function createTextLocator(
  getDoc: DocGetter,
  text: string | RegExp,
  options: TextLocatorOptions = {},
  getApi: () => DebuggerApiView | undefined = () => undefined,
): Locator {
  const { exact = false, predicate: userPredicate, ...rest } = options;
  const predicate = (element: Element): boolean => {
    if (userPredicate && !userPredicate(element)) return false;
    return matchesTextElement(element, text, exact);
  };
  return createLocator(getDoc, 'body, body *', { ...rest, predicate }, getApi);
}
