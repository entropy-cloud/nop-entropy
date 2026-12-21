/**
 * DOM helpers. Security rule (design R-6): text-only rendering everywhere —
 * this module never assigns innerHTML / insertAdjacentHTML.
 */

export function h(tag, attrs = {}, ...children) {
    const el = document.createElement(tag);
    for (const [key, value] of Object.entries(attrs || {})) {
        if (value == null)
            continue;
        if (key === 'class')
            el.className = value;
        else if (key === 'dataset')
            Object.assign(el.dataset, value);
        else if (key.startsWith('on') && typeof value === 'function')
            el.addEventListener(key.slice(2), value);
        else if (key === 'value')
            el.value = value;
        else
            el.setAttribute(key, value);
    }
    appendChildren(el, children);
    return el;
}

function appendChildren(el, children) {
    for (const child of children.flat(Infinity)) {
        if (child == null || child === false)
            continue;
        el.append(child.nodeType ? child : document.createTextNode(String(child)));
    }
}

export function clear(el) {
    while (el.firstChild)
        el.removeChild(el.firstChild);
    return el;
}

/** Simple tree renderer: nodes are {label, children?, data?, expanded?}. */
export function renderTree(nodes, {onSelect, depth = 0} = {}) {
    const ul = h('ul', {class: 'aw-tree', role: depth === 0 ? 'tree' : 'group'});
    for (const node of nodes) {
        const hasChildren = node.children && node.children.length > 0;
        const li = h('li', {class: 'aw-tree__item', role: 'treeitem'},
                hasChildren
                        ? h('span', {
                            class: 'aw-tree__toggle',
                            onclick: e => {
                                const nested = li.querySelector(':scope > .aw-tree');
                                if (nested) {
                                    const hidden = nested.hidden;
                                    nested.hidden = !hidden;
                                    e.target.classList.toggle('aw-tree__toggle--open', hidden);
                                }
                            }
                        }, '▸')
                        : h('span', {class: 'aw-tree__toggle aw-tree__toggle--leaf'}, '·'),
                h('span', {
                    class: 'aw-tree__label',
                    onclick: () => onSelect && onSelect(node)
                }, node.label)
        );
        if (node.expanded || depth === 0) {
            if (hasChildren)
                li.append(renderTree(node.children, {onSelect, depth: depth + 1}));
        } else if (hasChildren) {
            const nested = renderTree(node.children, {onSelect, depth: depth + 1});
            nested.hidden = true;
            li.append(nested);
        }
        ul.append(li);
    }
    return ul;
}

/** Formats a JSON value as indented text (never HTML). */
export function prettyJson(value) {
    try {
        return typeof value === 'string' ? value : JSON.stringify(value, null, 2);
    } catch (e) {
        return String(value);
    }
}
