// Idleterino no celular — TRADER (16/12/2026). A MESMA tela (trader.js), o MESMO motor (trader-main.js) e a MESMA parte
// da página do jogo (trader-preload.js) do PC, que chegam criptografados no app (trader-codigo.idlcode) e só abrem com a
// licença do nick da conta principal (teste grátis, mensal ou vitalício — a mesma loja e o mesmo Pix do PC).
//
// Aqui fica só o que no PC é o Electron/Node:
//  · a licença (licenca.js do PC, com o WebCrypto do navegador: Ed25519 + AES-GCM);
//  · o "processo principal" do Trader: ipcMain, fs (arquivos guardados pelo app), fetch (pelo app: a página do jogo
//    não deixa buscar fora) e o executeJavaScript na conta principal (pelo app, que roda na página do jogo e devolve);
//  · os ajudantes da tela do PC ($, el, call, toast, go…).
//
// A ponte com o app (IdleterinoTrader) só existe nesta página (https://appassets.androidplatform.net), nunca no jogo.
'use strict';

// ---------------- ajudantes da tela (os mesmos do app.js do PC) ----------------
const $ = (s, root = document) => root.querySelector(s);
const el = (tag, cls, text) => { const e = document.createElement(tag); if (cls) e.className = cls; if (text != null) e.textContent = text; return e; };
const fmt = (n) => Number(n || 0).toLocaleString('pt-BR');
const clock = (ms) => { const m = Math.max(0, Math.ceil(ms / 60000)); return m >= 60 ? `${Math.floor(m / 60)}h${String(m % 60).padStart(2, '0')}` : `${m} min`; };
const timeStr = (d) => new Date(d).toLocaleTimeString('pt-BR', { hour: '2-digit', minute: '2-digit' });
const button = (text, cls, onclick) => { const b = el('button', cls, text); b.onclick = onclick; return b; };
const call = (ch, ...a) => window.idle.invoke(ch, ...a);
const S = { app: null, poke: { accounts: [], mainId: null } };
let page = 'inicio';
function go(p) {
  page = p;
  for (const b of document.querySelectorAll('.nav')) b.classList.toggle('on', b.dataset.page === p);
  for (const s of document.querySelectorAll('.page')) s.classList.toggle('on', s.id === `page-${p}`);
  if (p === 'trader' && typeof renderTrader === 'function') renderTrader();
  if (p === 'premium' && typeof renderPremium === 'function') renderPremium();
  if (typeof premFaixa === 'function') premFaixa();
  const pg = document.getElementById(`page-${p}`);
  if (pg) pg.scrollTop = 0;
}
function render() { if (page === 'trader' && typeof renderTrader === 'function') renderTrader(true); }
function toast(text) { const t = el('div', 'toast', text); $('#toasts').append(t); setTimeout(() => t.remove(), 4500); }
function openModal(card) { $('#modal-card').replaceChildren(card); $('#modal').hidden = false; }
function closeModal() { $('#modal').hidden = true; }
document.addEventListener('click', (e) => { if (e.target && e.target.id === 'modal') closeModal(); });
function mensagemInicio(t) { const m = document.getElementById('tr-cel-msg'); if (m) m.textContent = t; }

// ---------------- ponte com o app ----------------
const PONTE = window.IdleterinoTrader && typeof window.IdleterinoTrader.postMessage === 'function' ? window.IdleterinoTrader : null;
const esperando = new Map();
let seq = 0;
if (PONTE) PONTE.onmessage = (ev) => {
  const t = String(ev.data || '');
  // Resposta do jogo (executeJavaScript na conta principal): "R<id>:<json>", repassada pelo app sem abrir.
  if (t.charCodeAt(0) === 82 /* R */) {
    const i = t.indexOf(':');
    const f = esperando.get(Number(t.slice(1, i)));
    if (f) { let v = null; try { v = JSON.parse(t.slice(i + 1)); } catch {} f(v); }
    return;
  }
  let r; try { r = JSON.parse(t); } catch { return; }
  if (r && r.evento === 'abrirTrader') { if (typeof traderLiberado !== 'undefined' && traderLiberado) go('trader'); return; }
  const f = r && esperando.get(r.id);
  if (f) f(r.valor);
};
/** Pede algo ao app. Sem resposta no prazo (o jogo recarregou, sem internet…): null, como o .catch(() => null) do PC. */
function appCel(acao, dados, ms = 60000) {
  return new Promise((res) => {
    if (!PONTE) return res(null);
    const id = ++seq;
    const tm = setTimeout(() => { esperando.delete(id); res(null); }, ms);
    esperando.set(id, (v) => { clearTimeout(tm); esperando.delete(id); res(v); });
    PONTE.postMessage(JSON.stringify({ id, acao, dados: dados || {} }));
  });
}
try { if (navigator.clipboard) navigator.clipboard.writeText = (t) => appCel('copiar', { texto: String(t || '').slice(0, 5000) }).then(() => undefined); } catch {}

// ---------------- IPC (o mesmo nome de canal do PC) ----------------
const handlers = new Map();
const ipcMain = { handle: (ch, f) => handlers.set(ch, f), removeHandler: (ch) => handlers.delete(ch) };
const ouvintes = new Map();
function emitir(ch, p) { for (const f of ouvintes.get(ch) || []) { try { f(p); } catch {} } }
let prontoResolver;
const pronto = new Promise((r) => { prontoResolver = r; });
window.idle = {
  invoke: async (ch, ...a) => { await pronto; const f = handlers.get(ch); if (!f) throw new Error(`sem ${ch}`); return f({}, ...a); },
  on: (ch, f) => { if (!ouvintes.has(ch)) ouvintes.set(ch, []); ouvintes.get(ch).push(f); },
};

// ---------------- arquivos (guardados pelo app, na pasta privada dele) ----------------
const DADOS = '/dados';
const ARQ = new Map(); // caminho relativo a DADOS -> texto
let pacote = null;     // os arquivos do Trader (abertos com a licença): só na memória
const rel = (p) => { p = String(p); return p === DADOS ? '' : p.startsWith(`${DADOS}/`) ? p.slice(DADOS.length + 1) : null; };
const gravando = new Map();
function gravarDepois(nome) {
  if (gravando.has(nome)) return;
  gravando.set(nome, setTimeout(() => { gravando.delete(nome); if (ARQ.has(nome)) appCel('gravar', { nome, texto: ARQ.get(nome) }); }, 1500));
}
const enoent = (p) => { const e = new Error(`ENOENT: ${p}`); e.code = 'ENOENT'; return e; };
const fsCel = {
  readFileSync(p) {
    p = String(p);
    if (p.startsWith('/pacote/')) { const n = p.slice(8); if (pacote && typeof pacote[n] === 'string') return pacote[n]; throw enoent(p); }
    const r = rel(p);
    if (r != null && ARQ.has(r)) return ARQ.get(r);
    throw enoent(p);
  },
  writeFileSync(p, d) { const r = rel(p); if (!r) return; const t = String(d); if (ARQ.get(r) === t) return; ARQ.set(r, t); gravarDepois(r); },
  existsSync(p) { const r = rel(p); return r === '' || (r != null && (ARQ.has(r) || [...ARQ.keys()].some((k) => k.startsWith(`${r}/`)))); },
  mkdirSync() {},
  rmSync(p) { const r = rel(p); if (!r) return; for (const k of [...ARQ.keys()]) if (k === r || k.startsWith(`${r}/`)) { ARQ.delete(k); appCel('apagar', { nome: k }); } },
  readdirSync(p) {
    const r = rel(p); if (r == null) throw enoent(p);
    const pre = r ? `${r}/` : '';
    const nomes = [...new Set([...ARQ.keys()].filter((k) => k.startsWith(pre)).map((k) => k.slice(pre.length).split('/')[0]))];
    if (!nomes.length && r) throw enoent(p);
    return nomes;
  },
  statSync(p) { const t = fsCel.readFileSync(p); return { size: t.length, isFile: () => true }; },
};
const pathCel = {
  sep: '/',
  join: (...p) => p.filter((x) => x != null && x !== '').join('/').replace(/\/+/g, '/'),
  dirname: (p) => { const s = String(p); const i = s.lastIndexOf('/'); return i > 0 ? s.slice(0, i) : '/'; },
  basename: (p) => String(p).split('/').pop(),
};
let versaoApp = '0';
const appShim = { getPath: () => DADOS, getVersion: () => versaoApp, isPackaged: true };

/** fetch pelo app (a loja, a hora do jogo e os dados do precificador): só esses endereços, o app confere. */
async function fetchCel(url, o = {}) {
  const r = await appCel('http', { url: String(url), metodo: o.method || 'GET', corpo: o.body == null ? null : String(o.body) }, 120000);
  if (!r || r.erro) throw new TypeError((r && r.erro) || 'Sem conexão.');
  const corpo = r.corpo == null ? '' : String(r.corpo);
  return { ok: r.status >= 200 && r.status < 300, status: r.status, headers: { get: (h) => (String(h).toLowerCase() === 'date' ? r.data || null : null) }, text: async () => corpo, json: async () => JSON.parse(corpo) };
}

// ---------------- conta principal (a página do jogo) ----------------
const execJogo1 = (js) => appCel('exec', { js: String(js) }, 120000);
async function execJogo(js) {
  js = String(js);
  // O motor do PC manda o código inteiro do trader-preload (~300 KB) em toda olhada; no celular isso pesa: só manda
  // quando a página ainda não tem o Trader encaixado (a página recarregou).
  if (js.includes("M.__plug('trader',")) {
    const st = await execJogo1("(function(){var M=window.__idleterinoMercado;if(!M||!M.__plug)return -1;return M.extra&&M.extra.traderConfig?1:0})()");
    if (st === 1) return true;
    if (st !== 0) return false;
  }
  return execJogo1(js);
}
const wcPrincipal = { isDestroyed: () => false, executeJavaScript: (js) => execJogo(js), reload: () => { appCel('recarregarPrincipal'); }, getOSProcessId: () => 0 };
const views = { get: () => ({ webContents: wcPrincipal }), has: () => true };
async function nickPrincipal() {
  const t = await execJogo1('window.__idleterinoMercado && window.__idleterinoMercado.treinador ? window.__idleterinoMercado.treinador() : null');
  return t && t.nick ? String(t.nick) : null;
}
const ctxCel = {
  notify: (titulo, corpo) => { appCel('aviso', { titulo: String(titulo || '').slice(0, 120), texto: String(corpo || '').slice(0, 400) }); },
  send: (ch, p) => emitir(ch, p),
  showMain: () => {},
};

// ---------------- base64 / WebCrypto ----------------
const b64 = (s) => { const t = atob(String(s || '')); const u = new Uint8Array(t.length); for (let i = 0; i < t.length; i++) u[i] = t.charCodeAt(i); return u; };
const utf8 = new TextEncoder();
const deUtf8 = new TextDecoder();
const CHAVE_MESTRA = 'MCowBQYDK2VwAyEA3aew5ylt7TT0GE4u+utf51KfyH27cU18GOqEdqf1psQ=';
const chavesPub = new Map();
async function chavePub(der) {
  if (!chavesPub.has(der)) chavesPub.set(der, crypto.subtle.importKey('spki', b64(der), { name: 'Ed25519' }, false, ['verify']));
  return chavesPub.get(der);
}
async function confereAss(der, dados, ass) { try { return await crypto.subtle.verify({ name: 'Ed25519' }, await chavePub(der), b64(ass), dados); } catch { return false; } }
async function temEd25519() { try { await chavePub(CHAVE_MESTRA); return true; } catch { chavesPub.delete(CHAVE_MESTRA); return false; } }

// ---------------- LICENÇA (licenca.js do PC) ----------------
const LOJA_URL = 'https://idleterino-loja.idleterino.workers.dev';
const PLANOS = {
  teste: { nome: 'Teste grátis', dias: 3, preco: 0 },
  mensal: { nome: 'Mensal', dias: 30, preco: 24.9 },
  vitalicio: { nome: 'Vitalício', dias: null, preco: 79.9 },
};
const TOLERANCIA_MS = 24 * 3600 * 1000;
const DIA = 24 * 3600 * 1000;
const chavesRevogadas = new Set([]);
const nickDe = (n) => String(n || '').trim().toLowerCase();
const licenca = (() => {
  const arqLic = (nick) => `licencas/${nickDe(nick).replace(/[^a-z0-9_.-]/g, '_')}.json`;
  const ARQ_EST = 'licencas/estado.json';
  let est = null;
  function estado() {
    if (est) return est;
    try { est = JSON.parse(ARQ.get(ARQ_EST)); } catch { est = null; }
    est = est || {};
    if (!est.aparelho) est.aparelho = [...crypto.getRandomValues(new Uint8Array(12))].map((b) => b.toString(16).padStart(2, '0')).join('');
    est.maiorVisto = Number(est.maiorVisto) || 0;
    est.avisos = est.avisos || {};
    est.testeUsado = est.testeUsado || {};
    return est;
  }
  const salvarEstado = () => fsCel.writeFileSync(`${DADOS}/${ARQ_EST}`, JSON.stringify(estado()));

  let desvio = 0, desvioEm = 0;
  async function calibrar() {
    if (Date.now() - desvioEm < 30 * 60 * 1000) return;
    desvioEm = Date.now();
    try {
      const t0 = Date.now();
      const r = await fetchCel('https://pokeidle.io/', { method: 'HEAD' });
      const d = Date.parse(r.headers.get('date') || '');
      if (Number.isFinite(d)) desvio = d + (Date.now() - t0) / 2 - Date.now();
    } catch { desvioEm = Date.now() - 25 * 60 * 1000; }
  }
  function agora() {
    const e = estado();
    const t = Math.max(Date.now() + desvio, e.maiorVisto || 0);
    if (t - (e.maiorVisto || 0) > 60 * 1000) { e.maiorVisto = t; salvarEstado(); }
    return t;
  }

  const conferidas = new Map(); // texto -> resultado (a assinatura não muda)
  async function conferir(texto) {
    const chave = typeof texto === 'string' ? texto : JSON.stringify(texto);
    if (conferidas.has(chave)) return conferidas.get(chave);
    const r = await conferir0(texto);
    if (conferidas.size > 50) conferidas.clear();
    conferidas.set(chave, r);
    return r;
  }
  async function conferir0(texto) {
    let f;
    try { f = typeof texto === 'string' ? JSON.parse(texto) : texto; } catch { return { erro: 'Licença inválida.' }; }
    if (!f || f.formato !== 'idleterino-licenca' || !f.cert || typeof f.dados !== 'string' || typeof f.assinatura !== 'string') return { erro: 'Não é uma licença do Idleterino.' };
    let c;
    try {
      const cd = b64(f.cert.dados);
      if (!(await confereAss(CHAVE_MESTRA, cd, f.cert.assinatura))) return { erro: 'Licença com certificado inválido.' };
      c = JSON.parse(deUtf8.decode(cd));
    } catch { return { erro: 'Licença com certificado inválido.' }; }
    if (!c || c.papel !== 'licencas' || typeof c.pub !== 'string') return { erro: 'Licença com certificado inválido.' };
    if (c.id && chavesRevogadas.has(c.id)) return { erro: 'Licença de uma chave cancelada.' };
    let L;
    try {
      const d = b64(f.dados);
      if (!(await confereAss(c.pub, d, f.assinatura))) return { erro: 'Assinatura da licença inválida.' };
      L = JSON.parse(deUtf8.decode(d));
    } catch { return { erro: 'Assinatura da licença inválida.' }; }
    if (!L || !L.nick || !PLANOS[L.plano]) return { erro: 'Licença incompleta.' };
    if (c.validoAte && Number(L.emitida) > Number(c.validoAte)) return { erro: 'Licença emitida depois do prazo da chave.' };
    return { ok: true, L, cert: c };
  }
  async function lerLicenca(nick) {
    const t = ARQ.get(arqLic(nick));
    if (!t) return null;
    const r = await conferir(t);
    return r.ok ? r.L : null;
  }
  const ouvintesLic = [];
  async function guardar(texto) {
    const r = await conferir(texto);
    if (!r.ok) return r;
    const atual = await lerLicenca(r.L.nick);
    if (atual && Number(atual.emitida) > Number(r.L.emitida)) return { ok: true, L: atual, velha: true };
    fsCel.writeFileSync(`${DADOS}/${arqLic(r.L.nick)}`, typeof texto === 'string' ? texto : JSON.stringify(texto));
    if (r.L.plano === 'teste') { estado().testeUsado[nickDe(r.L.nick)] = true; salvarEstado(); }
    for (const f of ouvintesLic) setTimeout(() => { try { f(r.L); } catch {} }, 0);
    return { ok: true, L: r.L };
  }
  async function situacao(nick) {
    const n = nickDe(nick);
    const base = { nick: n || null, lancado: true, loja: true, planos: PLANOS, testeUsado: !!(n && estado().testeUsado[n]) };
    if (!n) return { ...base, estado: 'nenhuma', permite: false };
    const L = await lerLicenca(n);
    if (!L || nickDe(L.nick) !== n) return { ...base, estado: 'nenhuma', permite: false };
    const t = agora();
    const info = { ...base, plano: L.plano, inicio: L.inicio || null, validoAte: L.validoAte || null, id: L.id || null, testeUsado: base.testeUsado || L.plano === 'teste' };
    if (L.revogada) return { ...info, estado: 'revogada', permite: false };
    if (L.plano === 'vitalicio' && !L.validoAte) return { ...info, estado: 'vitalicio', permite: true };
    const resta = (Number(L.validoAte) || 0) - t;
    if (resta > 0) return { ...info, estado: L.plano === 'teste' ? 'teste' : 'ativo', permite: true, restaMs: resta, dias: Math.max(1, Math.ceil((resta - 3600e3) / DIA)) };
    if (L.plano === 'mensal' && -resta < TOLERANCIA_MS) return { ...info, estado: 'tolerancia', permite: true, restaMs: TOLERANCIA_MS + resta, dias: 0 };
    return { ...info, estado: 'vencido', permite: false, vencidoHa: -resta };
  }
  const permite = async (nick) => (await situacao(nick)).permite;
  async function chaveDoCodigo(kid) {
    for (const nome of [...ARQ.keys()].filter((k) => k.startsWith('licencas/') && k.endsWith('.json') && k !== ARQ_EST)) {
      const r = await conferir(ARQ.get(nome));
      const k = r.ok && !r.L.revogada && r.L.k && typeof r.L.k[kid] === 'string' ? b64(r.L.k[kid]) : null;
      if (k && k.length === 32) return k;
    }
    return null;
  }
  async function pedir(caminho, corpo) {
    try {
      const r = await fetchCel(LOJA_URL + caminho, corpo ? { method: 'POST', body: JSON.stringify(corpo) } : {});
      const j = await r.json().catch(() => null);
      if (!r.ok || !j) return { ...(j || {}), erro: (j && j.erro) || `A loja respondeu ${r.status}.` };
      return j;
    } catch { return { erro: 'Sem conexão com a loja. Confira a internet e tente de novo.' }; }
  }
  async function receber(j, nick) {
    if (!j || !j.licenca) return null;
    const r = await guardar(j.licenca);
    if (!r.ok || nickDe(r.L.nick) !== nickDe(nick)) return null;
    return r.L;
  }
  async function atualizar(nick) {
    const n = nickDe(nick);
    if (!n) return situacao(n);
    const j = await pedir(`/v1/licenca?nick=${encodeURIComponent(n)}`);
    if (j && j.testeUsado) { estado().testeUsado[n] = true; salvarEstado(); }
    await receber(j, n);
    return situacao(n);
  }
  async function pedirTeste(nick) {
    const n = nickDe(nick);
    if (!n) return { erro: 'Entre no jogo com a conta principal (⭐) primeiro.' };
    if ((await situacao(n)).permite) return { erro: 'Esta conta já está com o Trader liberado.' };
    const j = await pedir('/v1/teste', { nick: n, aparelho: estado().aparelho });
    if (j.erro) { if (j.testeUsado) { estado().testeUsado[n] = true; salvarEstado(); } return { erro: j.erro }; }
    if (!(await receber(j, n))) return { erro: 'A licença do teste não confere. Tente de novo.' };
    return { ok: true, situacao: await situacao(n) };
  }
  async function criarPix(nick, plano) {
    const n = nickDe(nick);
    if (!n) return { erro: 'Entre no jogo com a conta principal (⭐) primeiro.' };
    if (plano !== 'mensal' && plano !== 'vitalicio') return { erro: 'Plano inválido.' };
    const j = await pedir('/v1/pix', { nick: n, plano, aparelho: estado().aparelho });
    if (j.erro) return { erro: j.erro };
    if (!j.id || typeof j.copiaECola !== 'string' || !/^000201[\x20-\x3b\x3d\x3f-\x7e]{20,600}$/.test(j.copiaECola)) return { erro: 'A loja não devolveu um Pix válido.' };
    // No celular, o Pix é pago no app do banco do próprio celular: o "copia e cola" (sem QR para ler).
    return { ok: true, id: String(j.id).slice(0, 80), copiaECola: j.copiaECola, qrSvg: null, valor: Number(j.valor) || PLANOS[plano].preco, plano, expiraEm: Number(j.expiraEm) || Date.now() + 30 * 60 * 1000 };
  }
  async function conferirPix(nick, id) {
    const n = nickDe(nick);
    const j = await pedir(`/v1/pix/${encodeURIComponent(String(id || '').slice(0, 80))}?nick=${encodeURIComponent(n)}`);
    if (j.erro) return { erro: j.erro };
    const L = await receber(j, n);
    return { status: L ? 'pago' : (j.status === 'expirado' ? 'expirado' : 'pendente'), situacao: await situacao(n) };
  }
  function avisar(s) {
    if (!s || !s.id) return;
    const e = estado();
    const marca = (k) => { const c = `${s.id}:${k}`; if (e.avisos[c]) return false; e.avisos[c] = Date.now(); salvarEstado(); return true; };
    const oQue = s.plano === 'teste' ? 'O teste grátis do Trader' : 'O seu plano mensal do Trader';
    if ((s.estado === 'ativo' || s.estado === 'teste') && s.restaMs <= 3 * DIA && s.restaMs > DIA && marca('3d')) ctxCel.notify('📈 Trader Premium', `${oQue} acaba em ${s.dias} dias.${s.plano === 'teste' ? ' Assine para continuar.' : ' Renove pelo Pix na aba Trader.'}`);
    else if ((s.estado === 'ativo' || s.estado === 'teste') && s.restaMs <= DIA && marca('1d')) ctxCel.notify('📈 Trader Premium', `${oQue} acaba amanhã.${s.plano === 'teste' ? ' Assine para continuar.' : ' Renove pelo Pix na aba Trader.'}`);
    else if (s.estado === 'tolerancia' && marca('venceu')) ctxCel.notify('📈 Trader Premium', 'O seu plano mensal venceu. O Trader segue por mais algumas horas: renove pelo Pix na aba Trader.');
    else if (s.estado === 'vencido' && marca('fim')) ctxCel.notify('📈 Trader Premium', `${oQue} acabou. O Trader parou de comprar; os seus anúncios e pokémon ficam como estão. Assine na aba Trader para voltar.`);
  }
  const comNick = async (f) => f(await nickPrincipal().catch(() => null));
  ipcMain.handle('app:licenca:situacao', () => comNick(async (n) => { await calibrar(); return situacao(n); }));
  ipcMain.handle('app:licenca:atualizar', () => comNick(async (n) => { await calibrar(); return atualizar(n); }));
  ipcMain.handle('app:licenca:teste', () => comNick((n) => pedirTeste(n)));
  ipcMain.handle('app:licenca:pix', (_e, plano) => comNick((n) => criarPix(n, plano)));
  ipcMain.handle('app:licenca:pixStatus', (_e, id) => comNick((n) => conferirPix(n, id)));
  let ultimaBusca = 0;
  async function ciclo() {
    await calibrar();
    const n = await nickPrincipal().catch(() => null);
    if (!n) return;
    if (Date.now() - ultimaBusca > 6 * 3600 * 1000) { ultimaBusca = Date.now(); await atualizar(n).catch(() => {}); }
    avisar(await situacao(n));
  }
  function iniciar() {
    // O jogo no celular pode levar mais de 20 s para abrir: até achar o nick (e buscar a licença), tenta a cada 20 s.
    let n = 0;
    const cedo = () => ciclo().catch(() => {}).then(() => { if (!ultimaBusca && ++n < 15) setTimeout(cedo, 20 * 1000); });
    setTimeout(cedo, 20 * 1000);
    setInterval(() => ciclo().catch(() => {}), 10 * 60 * 1000);
  }
  return { conferir, situacao, permite, chaveDoCodigo, iniciar, aoMudar: (f) => ouvintesLic.push(f), atualizar };
})();

// ---------------- O CÓDIGO DO TRADER (pacotes.js do PC: confere a assinatura e abre com a chave da licença) ----------------
const ARQUIVOS = ['trader-main.js', 'trader-preload.js', 'trader.js'];
async function abrirCodigo() {
  const texto = await appCel('codigo', {}, 30000);
  let f;
  try { f = JSON.parse(texto); } catch { return { erro: 'sem-codigo' }; }
  if (!f || f.formato !== 'idleterino-codigo' || typeof f.dados !== 'string' || typeof f.assinatura !== 'string') return { erro: 'Código do Trader inválido.' };
  const { assinatura, ...semAss } = f;
  if (!(await confereAss(CHAVE_MESTRA, utf8.encode(JSON.stringify(semAss)), assinatura))) return { erro: 'Código do Trader alterado ou não oficial.' };
  const k = await licenca.chaveDoCodigo(f.kid);
  if (!k) return { erro: 'sem-chave' };
  try {
    const chave = await crypto.subtle.importKey('raw', k, { name: 'AES-GCM' }, false, ['decrypt']);
    const claro = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: b64(f.iv) }, chave, b64(f.dados));
    const p = JSON.parse(deUtf8.decode(claro));
    if (p.nome !== 'trader' || !p.arquivos || ARQUIVOS.some((n) => typeof p.arquivos[n] !== 'string')) return { erro: 'Código do Trader incompleto.' };
    return { ok: true, p };
  } catch { return { erro: 'A chave da licença não abre este código (atualize o app).' }; }
}

let trader = null;
let carregando = false;
let tickTimer = null;
function rodarTrader(p) {
  let cache = { em: 0, ok: false };
  const liberado = async () => {
    if (Date.now() - cache.em < 60 * 1000) return cache.ok;
    const n = await nickPrincipal().catch(() => null);
    cache = { em: Date.now(), ok: !!n && (await licenca.permite(n)) };
    return cache.ok;
  };
  pacote = { ...p.arquivos };
  let config = {};
  try { config = JSON.parse(ARQ.get('config.json')) || {}; } catch {}
  const saveConfig = () => fsCel.writeFileSync(`${DADOS}/config.json`, JSON.stringify(config));
  const module = { exports: {} };
  // eslint-disable-next-line no-new-func
  new Function('module', 'exports', 'require', '__dirname', '__filename', 'fetch', pacote['trader-main.js'])(module, module.exports, () => ({}), '/pacote', '/pacote/trader-main.js', fetchCel);
  const t = module.exports({ ipcMain, views, mainAccId: () => 'principal', config, saveConfig, send: (ch, x) => emitir(`poke:${ch}`, x), ctx: ctxCel, app: appShim, path: pathCel, fs: fsCel, liberado });
  // A tela do Trader: como um <script> da página (o trader.js do PC conta com o escopo global).
  const s = document.createElement('script');
  s.textContent = pacote['trader.js'];
  document.body.append(s);
  tickTimer = setInterval(() => { t.tick().catch(() => {}); }, 30 * 1000);
  return t;
}
async function tentarTrader() {
  if (trader || carregando) return;
  carregando = true;
  try {
    const c = await abrirCodigo();
    if (!c.ok) {
      if (c.erro !== 'sem-chave') mensagemInicio(c.erro === 'sem-codigo' ? 'Este app veio sem o código do Trader. Atualize o Idleterino.' : c.erro);
      return;
    }
    trader = rodarTrader(c.p);
    vigiarPlano();
  } catch (e) {
    mensagemInicio(`Não deu para abrir o Trader: ${e && e.message ? e.message : e}`);
  } finally { carregando = false; }
}
// O plano acabou com o Trader rodando: recarrega a conta principal UMA vez (o código do Trader sai dela).
let vigiando = false;
function vigiarPlano() {
  if (vigiando) return;
  vigiando = true;
  let permitia = null;
  setInterval(async () => {
    const n = await nickPrincipal().catch(() => null);
    if (!n) return;
    const p = await licenca.permite(n);
    if (permitia === true && !p) {
      const tinha = await execJogo1('!!(window.__idleterinoMercado && window.__idleterinoMercado.extra && window.__idleterinoMercado.extra.traderConfig)');
      if (tinha) appCel('recarregarPrincipal');
      emitir('trader:licenca', await licenca.situacao(n));
    }
    permitia = p;
  }, 60 * 1000);
}

// Canais que no PC são de outras partes do app.
ipcMain.handle('app:pacote:info', () => ({ instalado: null, emUso: trader ? { nome: 'trader' } : null }));
ipcMain.handle('app:pintou', () => true);
ipcMain.handle('poke:pvp:comps', () => null);
ipcMain.handle('poke:anuncio:abrir', async (_e, id) => (await appCel('abrirAnuncio', { id: Number(id) }, 30000)) || { erro: 'O jogo ainda está carregando. Toque no link de novo em instantes.' });
ipcMain.handle('poke:trader:resumo', () => ({ achados: 0, compras: 0, vendidas: 0, lucro: { gold: 0, orb: 0 } })); // o motor troca pelo de verdade

// ---------------- começo ----------------
async function iniciarTraderCelular() {
  go('premium');
  if (!PONTE) { go('inicio'); mensagemInicio('Abra o Trader pelo app do Idleterino.'); return; }
  if (!(await temEd25519())) {
    go('inicio');
    mensagemInicio('Para usar o Trader, atualize o "Android System WebView" (e o Chrome) na Play Store e abra o Idleterino de novo.');
    return;
  }
  const ini = await appCel('iniciar', {}, 60000);
  if (ini && ini.arquivos) for (const [k, v] of Object.entries(ini.arquivos)) if (typeof v === 'string') ARQ.set(k, v);
  if (ini && ini.versao) versaoApp = String(ini.versao);
  prontoResolver();
  licenca.iniciar();
  licenca.aoMudar(() => tentarTrader());
  // Liberado: abre direto no Trader (os planos ficam no botão "Assinar"/"Renovar" da faixa em cima dele).
  const t0 = Date.now();
  const ir = setInterval(() => {
    if (Date.now() - t0 > 3 * 60 * 1000) return clearInterval(ir);
    if (typeof traderLiberado !== 'undefined' && traderLiberado && (page === 'premium' || page === 'inicio')) { clearInterval(ir); go('trader'); }
  }, 1000);
  await tentarTrader();
  setInterval(() => tentarTrader(), 5 * 60 * 1000);
  // Ainda sem o nick (o jogo carregando): tenta abrir de novo a cada 20 s no primeiro minuto e meio.
  let n = 0;
  const cedo = setInterval(() => { if (trader || ++n > 4) return clearInterval(cedo); tentarTrader(); }, 20 * 1000);
}
