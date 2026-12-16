import { createLocator } from './locator.js';
const IGNORED_TEXT_TAGS = new Set(['SCRIPT', 'STYLE', 'NOSCRIPT', 'TEMPLATE']);
function normalizeText(text) {
    return text.replace(/\s+/g, ' ').trim();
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
        return node.nodeValue ?? '';
    if (node.nodeType !== 1)
        return '';
    const el = node;
    if (IGNORED_TEXT_TAGS.has(el.tagName.toUpperCase()))
        return '';
    let out = '';
    for (let child = el.firstChild; child; child = child.nextSibling) {
        out += collectTextExcludingIgnored(child);
    }
    return out;
}
function readElementText(element) {
    if (IGNORED_TEXT_TAGS.has(element.tagName.toUpperCase()))
        return '';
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
export function createTextLocator(getDoc, text, options = {}, getApi = () => undefined) {
    const { exact = false, predicate: userPredicate, ...rest } = options;
    const predicate = (element) => {
        if (userPredicate && !userPredicate(element))
            return false;
        return matchesTextElement(element, text, exact);
    };
    return createLocator(getDoc, 'body, body *', { ...rest, predicate }, getApi);
}
