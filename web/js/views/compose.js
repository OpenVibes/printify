// Write or paste text (with # headings and - lists); it becomes a PDF and opens in the editor.
import { backend } from '../backend.js';
import { h, iconBtn } from '../ui.js';
import { openOverlay, closeOverlay, task, addFiles, openEditor } from '../app.js';

const DRAFT = 'printify.draft';

export function openComposeScreen(text = '', title = '') {
  const draft = JSON.parse(localStorage.getItem(DRAFT) || '{}');
  const titleIn = h('input.input', { placeholder: 'Title (optional)', 'aria-label': 'Title', value: title || (text ? '' : draft.title || '') });
  const body = h('textarea.input', {
    placeholder: 'Notes, a list, a letter…\n\n# Heading\n- bullet', 'aria-label': 'Text',
    value: text || draft.text || '', style: { flex: '1', minHeight: '260px' },
  });
  let size = draft.size || 11;
  const sizeOut = h('b', `${size} pt`);
  const sizeIn = h('input', { type: 'range', min: 8, max: 24, value: size, 'aria-label': 'Text size', oninput: () => { size = +sizeIn.value; sizeOut.textContent = `${size} pt`; save(); } });
  const save = () => localStorage.setItem(DRAFT, JSON.stringify({ title: titleIn.value, text: body.value, size }));
  titleIn.addEventListener('input', save);
  body.addEventListener('input', save);
  const next = h('button.btn.accent.small', {
    type: 'button',
    onclick: async () => {
      if (!body.value.trim() && !titleIn.value.trim()) { body.focus(); return; }
      const f = await task('Making document', () => backend().text(titleIn.value.trim(), body.value, size));
      if (!f) return;
      localStorage.removeItem(DRAFT);
      addFiles([f]);
      openEditor(f, { replace: true });
    },
  }, 'Next');
  const el = h('div.overlay', { role: 'dialog', 'aria-label': 'Write something', 'data-drop': 'own' },
    h('div.topbar', iconBtn('back', 'Back', closeOverlay), h('div.title.grow', 'Write something'), next),
    h('div.content', { style: { display: 'flex', flexDirection: 'column', gap: '12px' } },
      titleIn, body,
      h('div.slider-row', h('span', { style: { width: '84px' } }, 'Text size'), sizeIn, sizeOut),
      h('p.hint', { style: { margin: 0 } }, 'Start a line with # for a heading, or - for a list.')));
  openOverlay(el, { onKey: (e) => { if ((e.metaKey || e.ctrlKey) && e.key === 'Enter') { next.click(); return true; } return false; } });
  setTimeout(() => (text ? body : titleIn.value ? body : titleIn).focus());
}
