import{o as e}from"./rolldown-runtime-C0FnF6B9.js";import{Ll as t,dn as n,lc as r,nc as i,vc as a,za as ee}from"./code-editor-xYbCysFy.js";import{t as o}from"./schema-renderer-U6PBMHm9.js";import{j as s}from"./flow-designer-BWExCMnw.js";import{n as c}from"./defaults-CrhqB36v.js";import{t as l}from"./src-Bi1xBwTi.js";import{fi as u,ia as d,pi as f}from"./ui-BP2uK2aF.js";var p=a(),m=e(t(),1),h=i(),g=c();l(g);var _=o(),v=r(),y={fetcher:async function(e){return{status:0,data:null}},notify:(e,t)=>console.log(`[${e}] ${t}`)},b=`姓名：张三
年龄：30
地址：北京市朝阳区
电话：13800138000
邮箱：zhangsan@example.com
职位：高级工程师
部门：研发中心
入职日期：2023-01-15`,x=`姓名：张三
年龄：31
地址：上海市浦东新区
电话：13900139000
邮箱：zhangsan@example.com
职位：资深工程师
部门：研发中心
入职日期：2023-01-15
离职日期：2026-07-20`,S=`姓名：张三
年龄：30
地址：上海市浦东新区
电话：13800138000
邮箱：zhangsan@example.com
职位：高级工程师
部门：研发中心
入职日期：2023-01-15`,te=[{fileName:`src/user/profile.ts`,status:`modified`,oldContent:`export function getDisplayName(user: User): string {
  return user.name;
}

export function formatPhone(phone: string): string {
  return phone.replace(/(\\d{3})(\\d{4})(\\d{4})/, '$1****$3');
}`,newContent:`export function getDisplayName(user: User): string {
  return user.nickname ?? user.name;
}

export function formatPhone(phone: string): string {
  return phone.replace(/(\\d{3})(\\d{4})(\\d{4})/, '$1****$3');
}

export function formatEmail(email: string): string {
  return email.toLowerCase();
}`,language:`typescript`},{fileName:`src/user/constants.ts`,status:`added`,oldContent:``,newContent:`export const DEFAULT_PAGE_SIZE = 20;
export const MAX_UPLOAD_SIZE = 10 * 1024 * 1024;
export const SUPPORTED_LOCALES = ['zh-CN', 'en-US'] as const;
`,language:`typescript`},{fileName:`src/legacy/utils.js`,status:`deleted`,oldContent:`function legacyFormat(input) {
  return input.toString().padStart(2, '0');
}

module.exports = { legacyFormat };`,newContent:``,language:`javascript`},{fileName:`config/api-endpoints.json`,status:`modified`,oldContent:`{
  "baseUrl": "http://old-api.example.com",
  "timeout": 5000,
  "retryCount": 0
}`,newContent:`{
  "baseUrl": "https://api.example.com",
  "timeout": 10000,
  "retryCount": 3,
  "enableCompression": true
}`,language:`json`},{fileName:`README.md`,status:`added`,oldContent:``,newContent:`# User Service

## Getting Started
Run \`pnpm install\` then \`pnpm dev\`.

## API Documentation
See \`docs/api.md\` for details.
`}];function C(e){let t=(0,p.c)(46),{onBack:r}=e,[i,a]=(0,m.useState)(`split`),[o,c]=(0,m.useState)(!0),[l,C]=(0,m.useState)(!0),w;t[0]===Symbol.for(`react.memo_cache_sentinel`)?(w=typeof window<`u`?new URLSearchParams(window.location.search).get(`mode`):null,t[0]=w):w=t[0];let[T,E]=(0,m.useState)(w??`single`),D;t[1]!==o||t[2]!==l||t[3]!==i?(D={type:`diff-view`,oldContent:b,newContent:x,language:`plaintext`,viewType:i,showLineNumbers:l,showInlineDiff:o,defaultCollapsedLines:15,wrapLines:!1},t[1]=o,t[2]=l,t[3]=i,t[4]=D):D=t[4];let O=D,k;t[5]===O?k=t[6]:(k={...O,oldContent:b,newContent:x,middleContent:S},t[5]=O,t[6]=k);let A=k,j;t[7]!==o||t[8]!==l||t[9]!==i?(j={type:`diff-view`,files:te,activeFileIndex:0,viewType:i,showLineNumbers:l,showInlineDiff:o,defaultCollapsedLines:15,wrapLines:!1},t[7]=o,t[8]=l,t[9]=i,t[10]=j):j=t[10];let ne=T===`cross-file`?j:T===`three-column`?A:O,M;t[11]===Symbol.for(`react.memo_cache_sentinel`)?(M=(0,h.jsx)(ee,{className:`w-4 h-4`}),t[11]=M):M=t[11];let N;t[12]===r?N=t[13]:(N=(0,h.jsx)(n,{variant:`ghost`,size:`sm`,onClick:r,"aria-label":`Back to Home`,title:`Back to Home`,children:M}),t[12]=r,t[13]=N);let P;t[14]===Symbol.for(`react.memo_cache_sentinel`)?(P=(0,h.jsx)(`h1`,{className:`text-lg font-semibold`,children:`Diff View Demo`}),t[14]=P):P=t[14];let F;t[15]===N?F=t[16]:(F=(0,h.jsxs)(`div`,{className:`flex items-center gap-3 px-4 py-2 border-b border-border bg-background shrink-0`,children:[N,P]}),t[15]=N,t[16]=F);let I,L,R,z;t[17]===Symbol.for(`react.memo_cache_sentinel`)?(z=e=>E(e.target.value),I=(0,h.jsx)(f,{value:`single`,children:`Single File`}),L=(0,h.jsx)(f,{value:`three-column`,children:`Three-Column Compare`}),R=(0,h.jsx)(f,{value:`cross-file`,children:`Cross-File`}),t[17]=I,t[18]=L,t[19]=R,t[20]=z):(I=t[17],L=t[18],R=t[19],z=t[20]);let B;t[21]===T?B=t[22]:(B=(0,h.jsxs)(s,{className:`flex items-center gap-2 text-sm`,children:[`Mode:`,(0,h.jsxs)(u,{className:`text-sm`,value:T,onChange:z,children:[I,L,R]})]}),t[21]=T,t[22]=B);let V,H,U;t[23]===Symbol.for(`react.memo_cache_sentinel`)?(V=e=>a(e.target.value),H=(0,h.jsx)(f,{value:`split`,children:`Split`}),U=(0,h.jsx)(f,{value:`unified`,children:`Unified`}),t[23]=V,t[24]=H,t[25]=U):(V=t[23],H=t[24],U=t[25]);let W;t[26]===i?W=t[27]:(W=(0,h.jsxs)(s,{className:`flex items-center gap-2 text-sm`,children:[`View Type:`,(0,h.jsxs)(u,{className:`text-sm`,value:i,onChange:V,children:[H,U]})]}),t[26]=i,t[27]=W);let G;t[28]===Symbol.for(`react.memo_cache_sentinel`)?(G=e=>c(e===!0),t[28]=G):G=t[28];let K;t[29]===o?K=t[30]:(K=(0,h.jsxs)(s,{className:`flex items-center gap-2 text-sm`,children:[(0,h.jsx)(d,{checked:o,onCheckedChange:G}),`Inline Diff`]}),t[29]=o,t[30]=K);let q;t[31]===Symbol.for(`react.memo_cache_sentinel`)?(q=e=>C(e===!0),t[31]=q):q=t[31];let J;t[32]===l?J=t[33]:(J=(0,h.jsxs)(s,{className:`flex items-center gap-2 text-sm`,children:[(0,h.jsx)(d,{checked:l,onCheckedChange:q}),`Line Numbers`]}),t[32]=l,t[33]=J);let Y;t[34]!==B||t[35]!==W||t[36]!==K||t[37]!==J?(Y=(0,h.jsxs)(`div`,{className:`flex items-center gap-4 px-4 py-2 border-b border-border bg-muted/40 shrink-0`,children:[B,W,K,J]}),t[34]=B,t[35]=W,t[36]=K,t[37]=J,t[38]=Y):Y=t[38];let X=`diff-demo:${T}:${i}:${o}:${l}`,Z=ne,Q;t[39]!==X||t[40]!==Z?(Q=(0,h.jsx)(`div`,{className:`flex-1 min-h-0`,children:(0,h.jsx)(_,{schemaUrl:`diff-view://demo`,schema:Z,registry:g,env:y,formulaCompiler:v},X)}),t[39]=X,t[40]=Z,t[41]=Q):Q=t[41];let $;return t[42]!==Y||t[43]!==Q||t[44]!==F?($=(0,h.jsxs)(`div`,{className:`h-screen flex flex-col`,children:[F,Y,Q]}),t[42]=Y,t[43]=Q,t[44]=F,t[45]=$):$=t[45],$}export{C as DiffDemoPage};