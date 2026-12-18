// First run: choose a setup (this device's printers, or a Printify server), connect, sign in.
import { api, auth, setServer, serverUrl, hostServer, normalizeServer } from '../api.js';
import { h, clear, icon, logo, iconBtn } from '../ui.js';
import { state, start } from '../app.js';
import { getMode, setMode } from '../backend.js';

const DOCS = 'https://github.com/OpenVibes/printify#set-up-a-server';
let root;

function page(...kids) {
  clear(root, h('div.login', h('div.setup', logo(56), h('h1', 'Printify'), ...kids)));
}

/** Open the right screen for the saved setup, or the setup choice. */
export async function boot(el) {
  root = el;
  const mode = getMode();
  if (mode === 'device') return start('device');
  if (mode === 'server' && serverUrl) return connect(serverUrl, { quiet: true });
  return choose();
}

export function choose() {
  document.title = 'Printify';
  const device = h('button.choice', { type: 'button', onclick: () => start('device') },
    h('span.choice-ico', icon('print')),
    h('span.grow',
      h('b', "This device's printers"),
      h('span', 'Print to a Wi-Fi, Bluetooth or USB printer this device already knows. Files stay on this device. No server, no account.')));
  const server = h('button.choice', { type: 'button', onclick: () => serverForm() },
    h('span.choice-ico', icon('server')),
    h('span.grow',
      h('b', 'A Printify server'),
      h('span', 'A computer with the printer plugged in runs Printify. Print from anywhere that can reach it, queue jobs while the printer is off, and let AI assistants print.')));
  page(
    h('p.lead', 'Edit photos and PDFs, merge them, draw, and print. How do you want to print?'),
    h('div.choices', hostServer ? [server, device] : [device, server]),
    h('p.hint', 'You can change this later in Settings.'));
}

function serverForm(err = '') {
  const input = h('input.input', {
    type: 'url', inputMode: 'url', autocomplete: 'url', autocapitalize: 'off', spellcheck: false, required: true,
    placeholder: 'http://192.168.1.20:8810', value: serverUrl || hostServer, id: 'server', 'aria-describedby': 'server-hint',
  });
  const msg = h('p.err', { role: 'alert' }, err);
  const go = h('button.btn.accent.big', { type: 'submit' }, 'Connect');
  const form = h('form', {
    onsubmit: async (e) => {
      e.preventDefault();
      let url;
      try { url = normalizeServer(input.value); } catch { msg.textContent = "That doesn't look like a web address."; return; }
      go.disabled = true;
      await connect(url);
      go.disabled = false;
    },
  },
  h('label.field', h('span', 'Server address'), input),
  h('p.hint', { id: 'server-hint', style: { margin: '-4px 0 0' } }, 'The address of the computer running the Printify server, with its port (8810 unless you changed it).'),
  msg, go,
  h('div.row', { style: { justifyContent: 'space-between' } },
    h('button.link', { type: 'button', onclick: choose }, 'Back'),
    h('a.link', { href: DOCS, target: '_blank', rel: 'noopener' }, 'How to set up a server')));
  page(h('p.lead', 'Connect to your Printify server.'), form);
  input.focus();
}

/** Check the server, then sign in (or go straight in if it has no sign-in). */
async function connect(url, { quiet = false } = {}) {
  setServer(url);
  let cfg;
  try {
    cfg = await api.authConfig();
  } catch (e) {
    if (quiet) return offline(e.message);
    return serverForm(e.message);
  }
  setMode('server');
  state.authMode = cfg.auth === 'none' ? 'none' : 'accounts';
  if (cfg.auth === 'none') return start('server', await api.me());
  if (auth.token) {
    try { return await start('server', await api.me()); } catch (e) { if (e.status !== 401) return offline(e.message); auth.token = ''; }
  }
  return login(cfg);
}

function offline(message) {
  page(h('p.lead', message),
    h('button.btn.big', { type: 'button', onclick: () => location.reload() }, 'Try again'),
    h('button.link', { type: 'button', style: { alignSelf: 'center' }, onclick: () => serverForm() }, 'Change server'),
    h('button.link', { type: 'button', style: { alignSelf: 'center' }, onclick: () => { setMode(''); choose(); } }, 'Use this device instead'));
}

/** Sign in or create an account on a server with accounts. */
export function login(cfg = { registration_open: true, has_users: true }) {
  document.title = 'Printify';
  let register = !cfg.has_users;
  const err = h('p.err', { role: 'alert' });
  const email = h('input.input', { type: 'email', autocomplete: 'username', required: true, placeholder: 'you@example.com', id: 'email' });
  const name = h('input.input', { autocomplete: 'name', placeholder: 'What should we call you?', id: 'name' });
  const pw = h('input.input', { type: 'password', autocomplete: 'current-password', required: true, id: 'pw', style: { paddingRight: '50px' } });
  const eye = iconBtn('eye', 'Show password', () => {
    const show = pw.type === 'password';
    pw.type = show ? 'text' : 'password';
    eye.replaceChildren(icon(show ? 'eyeoff' : 'eye'));
    eye.setAttribute('aria-label', show ? 'Hide password' : 'Show password');
  });
  const submit = h('button.btn.accent.big', { type: 'submit' });
  const nameField = h('label.field', h('span', 'Name'), name);
  const pwHint = h('p.hint', { style: { margin: '-4px 0 0' } }, 'At least 8 characters');
  const switcher = h('button.link', { type: 'button', style: { alignSelf: 'center' } });
  const lead = h('p.lead');
  const sync = () => {
    nameField.hidden = !register;
    pwHint.hidden = !register;
    pw.autocomplete = register ? 'new-password' : 'current-password';
    submit.textContent = register ? 'Create account' : 'Sign in';
    switcher.textContent = register ? 'I have an account' : 'Create an account';
    switcher.hidden = !cfg.has_users || (!register && !cfg.registration_open);
    lead.textContent = !cfg.has_users ? 'Create the first account. It becomes the admin of this server.' : 'Sign in to your Printify server.';
    err.textContent = '';
  };
  switcher.onclick = () => { register = !register; sync(); (register ? name : email).focus(); };
  const form = h('form', {
    onsubmit: async (e) => {
      e.preventDefault();
      err.textContent = '';
      submit.disabled = true;
      try {
        const r = register ? await api.register(email.value.trim(), pw.value, name.value.trim()) : await api.login(email.value.trim(), pw.value);
        auth.token = r.token;
        await start('server', r.user);
      } catch (ex) { err.textContent = ex.message; } finally { submit.disabled = false; }
    },
  },
  nameField,
  h('label.field', h('span', 'Email'), email),
  h('label.field', h('span', 'Password'), h('div.pw', pw, eye)),
  pwHint, err, submit, switcher,
  h('p.hint', { style: { textAlign: 'center' } }, `Server: ${serverUrl} · `,
    h('button.link', { type: 'button', style: { padding: 0 }, onclick: () => serverForm() }, 'Change')));
  page(lead, form);
  sync();
  email.focus();
}

/** Called when the user signs out or the session ends. */
export function signedOutScreen() {
  if (getMode() === 'server' && serverUrl) return connect(serverUrl, { quiet: true });
  return choose();
}
