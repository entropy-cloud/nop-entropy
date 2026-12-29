import{dn as e,lc as t,nc as n,vc as r,za as i}from"./code-editor-xYbCysFy.js";import{t as a}from"./schema-renderer-U6PBMHm9.js";import{n as o}from"./defaults-CrhqB36v.js";import{t as s}from"./src-Bi1xBwTi.js";var c=r(),l=n(),u=o();s(u);var d=a(),f=t(),p={fetcher:async function(e){return{status:0,data:null}},notify:(e,t)=>console.log(`[${e}] ${t}`)};function m(e,t){return`${t.padEnd(30,` `)} // line ${e}`}function h(e){let t=[],n=[];for(let r=1;r<=e;r++)r%10==0?t.push(m(r,`function removedMethod_${r}()`)):r%7==0?(t.push(m(r,`const OLD_CONSTANT_${r} = 'old_value'`)),n.push(m(r,`const NEW_CONSTANT_${r} = 'new_value'`))):r%5==0?n.push(m(r,`function addedMethod_${r}()`)):(t.push(m(r,`const sharedVar_${r}`)),n.push(m(r,`const sharedVar_${r}`)));return t.join(`
`)+`
`+n.join(`
`)}var g=`import { useState, useEffect } from 'react';
import { Button, Card, Input, Dialog } from '@nop-chaos/ui';

${h(1500)}

export function LargeComponent() {
  const [count, setCount] = useState(0);
  useEffect(() => {
    document.title = \`Count: \${count}\`;
  }, [count]);
  return (
    <div>
      <Button onClick={() => setCount(c => c + 1)}>Increment</Button>
      <p>Count: {count}</p>
    </div>
  );
}`,_=g.replace(/function generateLineContent/g,`function generateLineContentV2`).replace(/const sharedVar/g,`const sharedVarNew`).replace(/OLD_CONSTANT/g,`OLD_CONSTANT_DEPRECATED`),v={type:`diff-view`,oldContent:`/**
 * User Management Module
 * @version 1.0.0
 */
${g}`,newContent:`/**
 * User Management Module
 * @version 2.0.0
 * @author Team
 * @deprecated Use v2 module
 */
${_}`,language:`typescript`,viewType:`split`,showLineNumbers:!0,showInlineDiff:!0,defaultCollapsedLines:0,wrapLines:!1};function y(t){let n=(0,c.c)(9),{onBack:r}=t,a;n[0]===Symbol.for(`react.memo_cache_sentinel`)?(a=(0,l.jsx)(i,{className:`w-4 h-4`}),n[0]=a):a=n[0];let o;n[1]===r?o=n[2]:(o=(0,l.jsx)(e,{variant:`ghost`,size:`sm`,onClick:r,"aria-label":`Back to Home`,title:`Back to Home`,children:a}),n[1]=r,n[2]=o);let s;n[3]===Symbol.for(`react.memo_cache_sentinel`)?(s=(0,l.jsx)(`h1`,{className:`text-lg font-semibold`,children:`Diff View Performance Scale (1500+ lines)`}),n[3]=s):s=n[3];let m;n[4]===o?m=n[5]:(m=(0,l.jsxs)(`div`,{className:`flex items-center gap-3 px-4 py-2 border-b border-border bg-background shrink-0`,children:[o,s]}),n[4]=o,n[5]=m);let h;n[6]===Symbol.for(`react.memo_cache_sentinel`)?(h=(0,l.jsx)(`div`,{className:`flex-1 min-h-0`,children:(0,l.jsx)(d,{schemaUrl:`diff-view://perf-scale`,schema:v,registry:u,env:p,formulaCompiler:f})}),n[6]=h):h=n[6];let g;return n[7]===m?g=n[8]:(g=(0,l.jsxs)(`div`,{className:`h-screen flex flex-col`,children:[m,h]}),n[7]=m,n[8]=g),g}export{y as DiffPerfScaleDemoPage};