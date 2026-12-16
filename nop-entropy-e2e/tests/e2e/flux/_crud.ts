/**
 * ft CRUD page helper — the flux-test counterpart of e2e-shared CrudListPage.
 *
 * DOM contracts (flux-guide 13-testing.md / FluxAdapter.ts):
 *  - list container: `[data-slot="crud"]`-family `.nop-crud`, table rows in
 *    `[data-slot="table-body"]` / tbody
 *  - add button: `[data-slot="crud-toolbar-main"]` button matching 新增|Add
 *  - dialog: `[data-slot="dialog-surface"], [data-slot="dialog-content"]`
 *  - field root: `[data-field="<name>"]` with `data-renderer` dispatching
 *  - combobox options: `[data-slot="combobox-item"][data-value="..."]`,
 *    open popup judged by `[data-slot="combobox-content"][data-open]`
 *  - confirm dialog: `[data-slot="alert-dialog-portal"]` visible buttons
 */
import { baseUrl, safeGoto, BASE_URL, FtLike, retryEvalTrue, sleep } from './_shared';

const DIALOG_SEL = '[data-slot="dialog-surface"],[data-slot="dialog-content"]';
const CONFIRM_BTN_SEL =
  '[data-slot="alert-dialog-portal"] button';

export class FtCrudPage {
  constructor(
    private ft: FtLike,
    private entityRoute: string,
  ) {}

  get baseUrl(): string {
    return BASE_URL;
  }

  /** Open `#/<route>` and wait for the CRUD table shell. */
  async goto(timeoutMs = 90_000): Promise<void> {
    await safeGoto(this.ft, `${BASE_URL}/#/${this.entityRoute}`);
    const visible = await retryEvalTrue(
      this.ft,
      `Boolean(document.querySelector('.nop-crud table, [data-slot="table-body"], tbody'))`,
      timeoutMs,
    );
    if (!visible) {
      // 冷启动兜底：reload 重挂载后重新等（对齐 waitForListWithReload）
      await safeGoto(this.ft, `${BASE_URL}/#/${this.entityRoute}/bounce`);
      await safeGoto(this.ft, `${BASE_URL}/#/${this.entityRoute}`);
      const retry = await retryEvalTrue(
        this.ft,
        `Boolean(document.querySelector('.nop-crud table, [data-slot="table-body"], tbody'))`,
        timeoutMs,
      );
      if (!retry) throw new Error(`CRUD list did not render for ${this.entityRoute}`);
    }
  }

  async waitForList(timeoutMs = 30_000): Promise<void> {
    await retryEvalTrue(
      this.ft,
      `Boolean(document.querySelector('.nop-crud table, [data-slot="table-body"], tbody'))`,
      timeoutMs,
    );
  }

  async assertListVisible(): Promise<void> {
    const ok = await retryEvalTrue(
      this.ft,
      `Boolean(document.querySelector('.nop-crud'))`,
      20_000,
    );
    if (!ok) throw new Error('.nop-crud not visible');
  }

  async clickAdd(): Promise<void> {
    await this.ft.evaluate(
      `(function(){
        const btns=Array.from(document.querySelectorAll('[data-slot="crud-toolbar-main"] button'));
        const btn=btns.find(b=>/新增|Add/.test(b.textContent||''));
        if(!btn)throw new Error('add button not found');
        btn.click();
      })()`,
    );
    const opened = await retryEvalTrue(this.ft, `Boolean(document.querySelector("${DIALOG_SEL}"))`, 15_000);
    if (!opened) throw new Error('add dialog did not open');
  }

  /** Fill a `[data-field]` text input inside the open dialog. */
  async fillField(fieldName: string, value: string | number): Promise<void> {
    const ok = await this.ft.evaluate<boolean>(
      `(function(){
        const dialog=document.querySelector("${DIALOG_SEL}");
        if(!dialog)return false;
        const field=dialog.querySelector('[data-field="${fieldName}"]');
        if(!field)return false;
        const input=field.querySelector('input:not([type="checkbox"]):not([type="radio"]),textarea');
        if(!input)return false;
        const proto=input.tagName==='TEXTAREA'?window.HTMLTextAreaElement.prototype:window.HTMLInputElement.prototype;
        const setter=Object.getOwnPropertyDescriptor(proto,'value');
        setter.set.call(input,String(${JSON.stringify(String(value))}));
        input.dispatchEvent(new Event('input',{bubbles:true}));
        return true;
      })()`,
    );
    if (!ok) throw new Error(`dialog field not fillable: ${fieldName}`);
  }

  /** Select a combobox/tree-select option by visible label inside the dialog. */
  async selectOption(fieldName: string, label: string): Promise<void> {
    for (let attempt = 0; attempt < 5; attempt++) {
      await this.ft.evaluate(
        `(function(){
          const open=document.querySelector('[data-slot="combobox-content"][data-open]');
          if(open)return;
          const dialog=document.querySelector("${DIALOG_SEL}");
          const field=dialog&&dialog.querySelector('[data-field="${fieldName}"]');
          if(!field)throw new Error('field not found: ${fieldName}');
          const trigger=field.querySelector('[data-slot="input-group"]')||field;
          trigger.dispatchEvent(new MouseEvent('pointerdown',{bubbles:true}));
          trigger.click();
        })()`,
      );
      await sleep(500);
      const picked = await this.ft.evaluate<boolean>(
        `(function(){
          const open=document.querySelector('[data-slot="combobox-content"][data-open]');
          if(!open)return false;
          const items=Array.from(open.querySelectorAll('[data-slot="combobox-item"]'));
          const target=items.find(x=>(x.textContent||'').includes(${JSON.stringify(label)}))
            || items.find(x=>(x.getAttribute('data-value')||'')===${JSON.stringify(label)});
          if(!target)return false;
          target.click();
          return true;
        })()`,
      );
      if (picked) {
        await sleep(400);
        return;
      }
    }
    throw new Error(`combobox option not selectable: ${fieldName}=${label}`);
  }

  async clickSave(): Promise<void> {
    await this.ft.evaluate(
      `(function(){
        const dialog=document.querySelector("${DIALOG_SEL}");
        if(!dialog)throw new Error('dialog not open');
        const btns=Array.from(dialog.querySelectorAll('button'));
        const btn=btns.find(b=>/确定|确认|保存|Submit|Save|提交/.test(b.textContent||''));
        if(!btn)throw new Error('save button not found');
        btn.click();
      })()`,
    );
  }

  /** Wait until no open dialog remains (save completed without validation error). */
  async waitForDialogClosed(timeoutMs = 15_000): Promise<void> {
    const closed = await retryEvalTrue(
      this.ft,
      `(function(){
        const d=document.querySelector("${DIALOG_SEL}");
        return !d || d.getAttribute('data-open')!=='true';
      })()`,
      timeoutMs,
    );
    if (!closed) throw new Error('dialog still open (validation failed?)');
  }

  /**
   * Deep row find (跨页定位): filter by the query field whose label matches
   * `filterLabel` when present, then paginate (next buttons) until the row
   * appears. Mirrors CrudListPage.findRowDeepOrFail semantics.
   */
  async deepFindRow(rowText: string, filterLabel?: string, maxPages = 10): Promise<void> {
    // refresh first（对齐 findRowDeep 的刷新语义）
    await this.ft.evaluate(
      `(function(){
        const scope=document.querySelector('.nop-crud')||document;
        const btn=Array.from(scope.querySelectorAll('button')).find(b=>/刷新|Refresh/.test(b.textContent||''));
        if(btn)btn.click();
      })()`,
    ).catch(() => {});
    await sleep(1500);

    if (filterLabel) {
      // 按标签找查询字段：.nop-field 内 label 文案匹配
      await this.ft.evaluate(
        `(function(){
          const fields=Array.from(document.querySelectorAll('.nop-field,[data-field]'));
          const field=fields.find(f=>Array.from(f.querySelectorAll('label')).some(l=>(l.textContent||'').includes(${JSON.stringify(filterLabel)})));
          if(!field)return;
          const input=field.querySelector('input:not([type="checkbox"]):not([type="radio"]),textarea');
          if(!input)return;
          const proto=input.tagName==='TEXTAREA'?window.HTMLTextAreaElement.prototype:window.HTMLInputElement.prototype;
          Object.getOwnPropertyDescriptor(proto,'value').set.call(input,${JSON.stringify(rowText)});
          input.dispatchEvent(new Event('input',{bubbles:true}));
          const scope=document.querySelector('.nop-crud')||document;
          const btn=Array.from(scope.querySelectorAll('button')).find(b=>/^搜索$|^查询$/.test((b.textContent||'').trim()));
          if(btn)btn.click();
          else input.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',bubbles:true}));
        })()`,
      );
      await sleep(2000);
    }

    for (let page = 0; page < maxPages; page++) {
      const found = await this.ft.evaluate<boolean>(
        `(function(){
          const rows=document.querySelectorAll('.nop-crud tbody tr, [data-slot="table-body"] tr');
          return Array.from(rows).some(r=>(r.textContent||'').includes(${JSON.stringify(rowText)}));
        })()`,
      );
      if (found) return;
      const nextClicked = await this.ft.evaluate<boolean>(
        `(function(){
          const scope=document.querySelector('.nop-crud')||document;
          const btns=Array.from(scope.querySelectorAll('button')).filter(b=>b.offsetParent!==null&&!b.disabled);
          const next=btns.find(b=>/下一页|Next|>$/.test((b.textContent||'').trim())||b.getAttribute('aria-label')==='next');
          if(!next)return false;
          next.click();
          return true;
        })()`,
      );
      if (!nextClicked) break;
      await sleep(1500);
    }
    throw new Error('deepFindRow: row not found across pages: ' + rowText);
  }

  /** Search via the list filter input for a field (search input by name convention). */
  async searchField(fieldName: string, value: string): Promise<void> {    // 契约：查询表单字段根 [data-field]，内含 input；提交按钮 文案 搜索|查询
    await this.ft.evaluate(
      `(function(){
        const field=document.querySelector('[data-field="${fieldName}"]');
        const input=field&&field.querySelector('input:not([type="checkbox"]):not([type="radio"]),textarea');
        if(!input)throw new Error('search input not found: ${fieldName}');
        const proto=input.tagName==='TEXTAREA'?window.HTMLTextAreaElement.prototype:window.HTMLInputElement.prototype;
        Object.getOwnPropertyDescriptor(proto,'value').set.call(input,'');
        input.dispatchEvent(new Event('input',{bubbles:true}));
        Object.getOwnPropertyDescriptor(proto,'value').set.call(input,${JSON.stringify(value)});
        input.dispatchEvent(new Event('input',{bubbles:true}));
      })()`,
    );
    await this.ft.evaluate(
      `(function(){
        const scope=document.querySelector('.nop-crud')||document.querySelector('main')||document;
        const btn=Array.from(scope.querySelectorAll('button')).find(b=>/^搜索$|^查询$/.test((b.textContent||'').trim()));
        if(btn){btn.click();return;}
        const field=document.querySelector('[data-field="${fieldName}"]');
        const input=field&&field.querySelector('input');
        if(input)input.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',bubbles:true}));
      })()`,
    );
    await sleep(1500);
  }

  async getRowCount(): Promise<number> {
    return this.ft.evaluate<number>(
      `(function(){
        const rows=document.querySelectorAll('.nop-crud tbody tr, [data-slot="table-body"] tr');
        let n=0;
        rows.forEach(r=>{ if((r.textContent||'').trim().length>0) n++; });
        return n;
      })()`,
    );
  }

  /** Deep row find: refresh + page-size handling assumed done; match by text. */
  async waitForRow(text: string, timeoutMs = 20_000): Promise<void> {
    const found = await retryEvalTrue(
      this.ft,
      `(function(){
        const rows=document.querySelectorAll('.nop-crud tbody tr, [data-slot="table-body"] tr');
        return Array.from(rows).some(r=>(r.textContent||'').includes(${JSON.stringify(text)}));
      })()`,
      timeoutMs,
    );
    if (!found) throw new Error('row not found: ' + text);
  }

  /** Row action dropdown without confirm dialog (编辑/查看 style actions). */
  async rowAction(rowText: string, actionPattern: string): Promise<boolean> {
    await this.ft.evaluate(
      `(function(){
        const rows=Array.from(document.querySelectorAll('.nop-crud tbody tr, [data-slot="table-body"] tr'));
        const row=rows.find(r=>(r.textContent||'').includes(${JSON.stringify(rowText)}));
        if(!row)throw new Error('row not found: ${rowText}');
        const btns=Array.from(row.querySelectorAll('button'));
        const more=btns.find(b=>/更多|More|操作|…|\\\\u22ef/.test(b.textContent||''))||btns[btns.length-1];
        if(!more)throw new Error('row action trigger not found');
        more.click();
      })()`,
    );
    await sleep(500);
    return this.ft.evaluate<boolean>(
      `(function(){
        const items=Array.from(document.querySelectorAll('[role="menuitem"],[data-slot="dropdown-menu-item"],[role="menu"] button,[data-slot="popover-content"] button'));
        const target=items.find(x=>/${actionPattern}/.test(x.textContent||''));
        if(!target)return false;
        target.click();
        return true;
      })()`,
    );
  }

  /** Open the edit dialog for a row without saving (for intermediate interactions). */
  async editRowOpen(rowText: string): Promise<void> {
    for (let attempt = 0; attempt < 2; attempt++) {
      if (await this.rowAction(rowText, '编辑|Edit')) break;
      await sleep(800);
    }
    const opened = await retryEvalTrue(this.ft, `Boolean(document.querySelector("${DIALOG_SEL}"))`, 15_000);
    if (!opened) throw new Error('edit dialog did not open');
  }

  /** Edit a row via 编辑 row action, apply field changes, save, wait for close. */
  async editRow(rowText: string, changes: Record<string, string>): Promise<void> {
    for (let attempt = 0; attempt < 2; attempt++) {
      if (await this.rowAction(rowText, '编辑|Edit')) break;
      await sleep(800);
    }
    const opened = await retryEvalTrue(this.ft, `Boolean(document.querySelector("${DIALOG_SEL}"))`, 15_000);
    if (!opened) throw new Error('edit dialog did not open');
    for (const [fieldName, value] of Object.entries(changes)) {
      await this.fillField(fieldName, value);
    }
    await this.clickSave();
    await this.waitForDialogClosed();
    await this.waitForList();
  }

  /** Row action via the row action dropdown + confirm dialog, with retry. */
  async rowActionWithConfirm(rowText: string, actionPattern: string): Promise<void> {
    for (let attempt = 0; attempt < 2; attempt++) {
      await this.ft.evaluate(
        `(function(){
          const rows=Array.from(document.querySelectorAll('.nop-crud tbody tr, [data-slot="table-body"] tr'));
          const row=rows.find(r=>(r.textContent||'').includes(${JSON.stringify(rowText)}));
          if(!row)throw new Error('row not found: ${rowText}');
          const btns=Array.from(row.querySelectorAll('button'));
          const more=btns.find(b=>/更多|More|操作|…|\\\\u22ef/.test(b.textContent||''))||btns[btns.length-1];
          if(!more)throw new Error('row action trigger not found');
          more.click();
        })()`,
      );
      await sleep(500);
      const clicked = await this.ft.evaluate<boolean>(
        `(function(){
          const items=Array.from(document.querySelectorAll('[role="menuitem"],[data-slot="dropdown-menu-item"],[role="menu"] button,[data-slot="popover-content"] button'));
          const target=items.find(x=>/${actionPattern}/.test(x.textContent||''));
          if(!target)return false;
          target.click();
          return true;
        })()`,
      );
      await sleep(500);
      if (clicked && (await this.tryClickConfirm())) {
        await this.waitForList();
        return;
      }
      await sleep(800);
    }
    throw new Error('row action confirm never appeared: ' + actionPattern);
  }

  async tryClickConfirm(): Promise<boolean> {
    for (let attempt = 0; attempt < 3; attempt++) {
      const appeared = await this.ft.evaluate<boolean>(
        `(function(){
          const btns=Array.from(document.querySelectorAll("${CONFIRM_BTN_SEL}")).filter(b=>b.offsetParent!==null);
          const btn=btns.find(b=>/^(确认|确定|OK)$/.test((b.textContent||'').trim()));
          if(!btn)return false;
          btn.click();
          return true;
        })()`,
      );
      if (!appeared) return false;
      const closed = await retryEvalTrue(
        this.ft,
        `(function(){
          const btns=Array.from(document.querySelectorAll("${CONFIRM_BTN_SEL}")).filter(b=>b.offsetParent!==null);
          return btns.length===0;
        })()`,
        5_000,
      );
      if (closed) return true;
      await sleep(500);
    }
    throw new Error('confirm dialog did not close after click');
  }

  /** Open the view dialog for a row (查看 action) and read a view field value. */
  async viewRowField(rowText: string, fieldName: string): Promise<string> {
    for (let attempt = 0; attempt < 2; attempt++) {
      await this.ft.evaluate(
        `(function(){
          const rows=Array.from(document.querySelectorAll('.nop-crud tbody tr, [data-slot="table-body"] tr'));
          const row=rows.find(r=>(r.textContent||'').includes(${JSON.stringify(rowText)}));
          if(!row)throw new Error('row not found: ${rowText}');
          const btns=Array.from(row.querySelectorAll('button'));
          const more=btns.find(b=>/更多|More|操作|…|\\\\u22ef/.test(b.textContent||''))||btns[btns.length-1];
          more.click();
        })()`,
      );
      await sleep(500);
      const opened = await this.ft.evaluate<boolean>(
        `(function(){
          const items=Array.from(document.querySelectorAll('[role="menuitem"],[data-slot="dropdown-menu-item"],[role="menu"] button,[data-slot="popover-content"] button'));
          const target=items.find(x=>/查看|详情|View/.test(x.textContent||''));
          if(!target)return false;
          target.click();
          return true;
        })()`,
      );
      if (opened) break;
      await sleep(800);
    }
    const visible = await retryEvalTrue(
      this.ft,
      `Boolean(document.querySelector("${DIALOG_SEL}"))`,
      15_000,
    );
    if (!visible) throw new Error('view dialog did not open');
    const value = await this.ft.evaluate<string>(
      `(function(){
        const dialog=document.querySelector("${DIALOG_SEL}");
        const field=dialog.querySelector('[data-field="${fieldName}"]');
        return field?(field.textContent||'').trim():'';
      })()`,
    );
    // 关闭查看面板（右上角 X 或 ESC 兜底）
    await this.ft.evaluate(
      `(function(){
        const dialog=document.querySelector("${DIALOG_SEL}");
        const close=dialog&&Array.from(dialog.querySelectorAll('button')).find(b=>/关闭|Close/.test(b.textContent||'')||b.querySelector('[data-slot="dialog-close"],svg'));
        if(close)close.click();
      })()`,
    ).catch(() => {});
    await sleep(400);
    return value;
  }

  /** Read a cell value from the row containing `rowText` in the given field column. */
  async readTableField(rowText: string, fieldName: string): Promise<string> {
    return this.ft.evaluate<string>(
      `(function(){
        const rows=Array.from(document.querySelectorAll('.nop-crud tbody tr, [data-slot="table-body"] tr'));
        const row=rows.find(r=>(r.textContent||'').includes(${JSON.stringify(rowText)}));
        if(!row)return '';
        const cell=row.querySelector('td[data-field="${fieldName}"], [data-slot="table-cell"][data-field="${fieldName}"]');
        if(cell)return (cell.textContent||'').trim();
        return '';
      })()`,
    );
  }
}
