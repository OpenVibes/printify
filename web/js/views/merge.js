// Merge: put PDFs and photos in order and join them into one PDF.
import { backend } from '../backend.js';
import { h, clear, icon, iconBtn, authImg, pickFiles, dialog, toast, plural, sizeLabel, stamp } from '../ui.js';
import { state, openOverlay, closeOverlay, task, addFiles, openEditor, mergeNow, isDevice } from '../app.js';

export function openMergeScreen() {
  const list = h('div.stack', { style: { gap: '8px' } });
  const nameIn = h('input.input', { placeholder: `Merged ${stamp()}`, 'aria-label': 'Name of the merged PDF' });
  const go = h('button.btn.accent.big', { type: 'button', style: { width: '100%' }, onclick: merge });
  let dragFrom = null;

  function move(from, to) {
    const l = state.mergeList;
    if (to < 0 || to >= l.length || from === to) return;
    const [x] = l.splice(from, 1);
    l.splice(to, 0, x);
    render();
    list.querySelectorAll('.mrow')[to]?.querySelector(from < to ? '[data-dir=down]' : '[data-dir=up]')?.focus();
  }

  function render() {
    const l = state.mergeList;
    clear(list, l.length ? l.map((f, i) => {
      const row = h('div.card.mrow', {
        draggable: 'true',
        ondragstart: (e) => { dragFrom = i; row.classList.add('dragging'); e.dataTransfer.effectAllowed = 'move'; e.dataTransfer.setData('text/plain', String(i)); },
        ondragend: () => row.classList.remove('dragging'),
        ondragover: (e) => { if (dragFrom !== null) e.preventDefault(); },
        ondrop: (e) => { e.preventDefault(); e.stopPropagation(); if (dragFrom !== null) move(dragFrom, i); dragFrom = null; },
      },
      h('span', { style: { color: 'var(--muted)', cursor: 'grab' }, title: 'Drag to reorder' }, icon('drag', 's')),
      h('span.n', i + 1),
      h('div.thumb-sm', authImg(() => backend().thumb(f))),
      h('div.grow', h('div.ellipsis', { style: { fontWeight: 600 } }, f.name),
        h('div.hint', `${f.kind === 'pdf' ? plural(f.page_count, 'page') : 'Photo'} · ${sizeLabel(f.size)}`)),
      iconBtn('up', `Move ${f.name} up`, () => move(i, i - 1), { disabled: i === 0, 'data-dir': 'up' }),
      iconBtn('down', `Move ${f.name} down`, () => move(i, i + 1), { disabled: i === l.length - 1, 'data-dir': 'down' }),
      iconBtn('close', `Remove ${f.name}`, () => { l.splice(i, 1); render(); }));
      return row;
    }) : h('div.card.empty', h('b', { style: { color: 'var(--ink)' } }, 'Nothing to merge yet'),
      h('p', { style: { margin: '6px 0 0' } }, 'Add PDFs and photos. Each photo becomes a page of its own size.')));
    const pages = l.reduce((a, f) => a + (f.page_count || 1), 0);
    go.disabled = l.length < 1;
    go.textContent = l.length > 1 ? `Merge ${l.length} files (${plural(pages, 'page')})` : l.length ? 'Make a PDF' : 'Merge';
  }

  function fromLibrary() {
    const picked = [];
    const grid = h('div.grid.small', { style: { maxHeight: '55vh', overflowY: 'auto', padding: '4px' } });
    const count = h('span.hint');
    const paint = () => {
      for (const t of grid.children) t.classList.toggle('sel', picked.includes(t.dataset.id));
      count.textContent = picked.length ? `${picked.length} chosen, added in the order you pick them` : 'Pick files in the order you want them';
    };
    for (const f of state.files) {
      grid.append(h('div.tile', { 'data-id': f.id },
        h('button.thumb', { type: 'button', 'aria-label': f.name, onclick: () => { const k = picked.indexOf(f.id); k >= 0 ? picked.splice(k, 1) : picked.push(f.id); paint(); } },
          authImg(() => backend().thumb(f)), h('span.check', icon('check', 's'))),
        h('div.name.ellipsis', f.name)));
    }
    paint();
    const close = dialog({
      title: 'Add from library', wide: true,
      body: state.files.length ? h('div', grid, count) : h('p.hint', 'Your library is empty.'),
      actions: [h('button.btn.ghost.small', { type: 'button', onclick: () => close() }, 'Cancel'),
        h('button.btn.small', { type: 'button', onclick: () => {
          close();
          for (const id of picked) { const f = state.files.find((x) => x.id === id); if (f) state.mergeList.push(f); }
          render();
        } }, 'Add')],
    });
  }

  async function fromDevice() {
    const files = await pickFiles();
    if (!files.length) return;
    const out = await task(isDevice() ? 'Adding' : 'Uploading', () => backend().upload(files, { combine: false }));
    if (!out) return;
    addFiles(out);
    state.mergeList.push(...out);
    render();
  }

  async function merge() {
    const f = await mergeNow(nameIn.value.trim());
    if (!f) return;
    toast(`Merged into “${f.name}” (${plural(f.page_count, 'page')})`);
    openEditor(f, { replace: true });
  }

  const el = h('div.overlay', { role: 'dialog', 'aria-label': 'Merge', 'data-drop': 'own' },
    h('div.topbar', iconBtn('back', 'Back', closeOverlay), h('div.title.grow', 'Merge into one PDF')),
    h('div.content', { style: { display: 'flex', flexDirection: 'column', gap: '12px' } },
      h('label.field', h('span', 'Name'), nameIn),
      list,
      h('div.row', { style: { flexWrap: 'wrap' } },
        h('button.btn.outline.small', { type: 'button', onclick: fromLibrary }, icon('library', 's'), 'Add from library'),
        h('button.btn.outline.small', { type: 'button', onclick: fromDevice }, icon('upload', 's'), 'Add files'))),
    h('div.footer', h('div.inner', go)));
  // Files dropped on this screen join the list.
  el.addEventListener('dragover', (e) => { if ([...e.dataTransfer.types].includes('Files')) e.preventDefault(); });
  el.addEventListener('drop', async (e) => {
    const files = [...(e.dataTransfer?.files || [])];
    if (!files.length) return;
    e.preventDefault(); e.stopPropagation();
    const out = await task(isDevice() ? 'Adding' : 'Uploading', () => backend().upload(files, { combine: false }));
    if (out) { addFiles(out); state.mergeList.push(...out); render(); }
  });
  openOverlay(el);
  render();
}
