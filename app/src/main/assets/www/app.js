/* Calendário + Galeria privada — lógica das telas.
   O visual (HTML/CSS) vem pronto; aqui ficam navegação, dados e chamadas ao Android (ponte NB). */
(function () {
'use strict';
var BASE = 'https://calendario.local';
function $(id) { return document.getElementById(id); }
function qs(s, r) { return (r || document).querySelector(s); }
function qa(s, r) { return Array.prototype.slice.call((r || document).querySelectorAll(s)); }
function esc(s) { return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]; }); }
function icon(n) { return '<img src="assets/icons/' + n + '.svg" class="uiicon" aria-hidden="true">'; }
function thumbUrl(id) { return BASE + '/thumb/' + id; }
function mediaUrl(id) { return BASE + '/media/' + id; }

/* ---------- ponte com o Android ---------- */
var N = {
  _id: 0, _cb: {},
  call: function (m, a) {
    return new Promise(function (res, rej) {
      if (!window.NB) { rej(new Error('sem ponte')); return; }
      var id = ++N._id; N._cb[id] = { res: res, rej: rej };
      try { window.NB.call(m, JSON.stringify(a || {}), id); } catch (e) { delete N._cb[id]; rej(e); }
    });
  }
};
window.__n = function (id, ok, payload) {
  var c = N._cb[id]; if (!c) return; delete N._cb[id];
  if (ok) c.res(payload); else { var e = new Error((payload && payload.error) || 'erro'); e.code = payload && payload.code; c.rej(e); }
};
var evHandlers = {};
window.__ev = function (name, payload) { if (evHandlers[name]) evHandlers[name](payload); };

/* ---------- estado ---------- */
var MONTHS = { pt: ['JANEIRO', 'FEVEREIRO', 'MARÇO', 'ABRIL', 'MAIO', 'JUNHO', 'JULHO', 'AGOSTO', 'SETEMBRO', 'OUTUBRO', 'NOVEMBRO', 'DEZEMBRO'], en: ['JANUARY', 'FEBRUARY', 'MARCH', 'APRIL', 'MAY', 'JUNE', 'JULY', 'AUGUST', 'SEPTEMBER', 'OCTOBER', 'NOVEMBER', 'DECEMBER'], es: ['ENERO', 'FEBRERO', 'MARZO', 'ABRIL', 'MAYO', 'JUNIO', 'JULIO', 'AGOSTO', 'SEPTIEMBRE', 'OCTUBRE', 'NOVIEMBRE', 'DICIEMBRE'] };
var MSHORT = { pt: ['JAN.', 'FEV.', 'MAR.', 'ABR.', 'MAI.', 'JUN.', 'JUL.', 'AGO.', 'SET.', 'OUT.', 'NOV.', 'DEZ.'], en: ['JAN.', 'FEB.', 'MAR.', 'APR.', 'MAY', 'JUN.', 'JUL.', 'AUG.', 'SEP.', 'OCT.', 'NOV.', 'DEC.'], es: ['ENE.', 'FEB.', 'MAR.', 'ABR.', 'MAY.', 'JUN.', 'JUL.', 'AGO.', 'SEP.', 'OCT.', 'NOV.', 'DIC.'] };
var WD = { pt: ['DOM', 'SEG', 'TER', 'QUA', 'QUI', 'SEX', 'SÁB'], en: ['SUN', 'MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT'], es: ['DOM', 'LUN', 'MAR', 'MIÉ', 'JUE', 'VIE', 'SÁB'] };
var COLOR_NAMES = { '#5b91ee': 'Azul', '#16b4a7': 'Verde-água', '#e47779': 'Vermelho', '#e5b85c': 'Amarelo', '#9a7be8': 'Roxo', '#8da1a5': 'Cinza' };
var LANG_NAMES = { pt: 'Português (Brasil)', en: 'English', es: 'Español' };
var DATE_FMT_NAMES = { DMY: 'DD/MM/AAAA', MDY: 'MM/DD/AAAA', YMD: 'AAAA-MM-DD' };
var SORT_NAMES = { recent: 'Mais recentes', old: 'Mais antigos', name: 'Nome', size: 'Tamanho' };
var VIEW_NAMES = { s: 'Grade pequena', l: 'Grade grande', list: 'Lista' };

function defaults() {
  return {
    v: 1, events: [],
    calendars: [{ id: 'c1', name: 'Pessoal', color: '#16b4a7', on: true }, { id: 'c2', name: 'Trabalho', color: '#5b91ee', on: true }],
    settings: { dynIcon: true, weekStart: 0, alerts: true, sound: true, vibrate: false, dark: true, eventColor: '#5b91ee', lang: 'pt', dateFmt: 'DMY', bio: false, lockOnExit: true, sortBy: 'recent', view: 's', videosFirst: false, confirmDelete: true, blockShots: true, autoBackup: true, incPhotos: true, incVideos: true, phoneGallery: true, deleteOriginal: true },
    gesture: { year: null, month: null, day: null, taps: 7 },
    sec: { fails: 0, lockUntil: 0, hasPin: false },
    firstRun: true, hasBackupPass: false, lastBackup: null, dirty: false, askedNotif: false
  };
}
var app = defaults();
var meta = { albums: [], items: [] };
var cur = new Date(), sel = new Date();
var stack = ['calendar'];
var unlocked = false, needLock = false, advOK = false;
var galleryFilter = 'Tudo', curAlbum = '', curId = null, ctxIds = [], editingId = null, detailEv = null, detailDate = null;
var selected = {}, selectMode = false, trashSelId = null;
var mode = 'main';

function merge(base, extra) {
  if (!extra) return base;
  var out = {};
  Object.keys(base).forEach(function (k) {
    var b = base[k], e = extra[k];
    if (e === undefined) out[k] = b;
    else if (b && typeof b === 'object' && !Array.isArray(b)) out[k] = merge(b, e);
    else out[k] = e;
  });
  Object.keys(extra).forEach(function (k) { if (!(k in out)) out[k] = extra[k]; });
  return out;
}
function uid(p) { return p + Date.now().toString(36) + Math.random().toString(36).slice(2, 6); }
var saveTimer = { app: 0, meta: 0 };
function saveApp() { clearTimeout(saveTimer.app); saveTimer.app = setTimeout(saveAppNow, 250); }
function saveAppNow() { clearTimeout(saveTimer.app); return N.call('state.saveApp', { json: JSON.stringify(app) }).catch(function () { }); }
function saveMeta() { app.dirty = true; clearTimeout(saveTimer.meta); saveTimer.meta = setTimeout(saveMetaNow, 250); saveApp(); }
function saveMetaNow() { clearTimeout(saveTimer.meta); return N.call('state.saveMeta', { json: JSON.stringify(meta) }).catch(function () { }); }
async function loadAll() {
  var st = await N.call('state.load');
  app = merge(defaults(), st.app ? JSON.parse(st.app) : null);
  if (st.meta) { try { meta = JSON.parse(st.meta); } catch (e) { } }
  if (!meta.albums) meta.albums = [];
  if (!meta.items) meta.items = [];
  organize();
  if (!app.migDel) { app.migDel = true; app.settings.deleteOriginal = true; }
  app.sec.hasPin = !!st.hasPin;
}

var EXT_MIME = { jpg: 'image/jpeg', jpeg: 'image/jpeg', png: 'image/png', gif: 'image/gif', webp: 'image/webp', heic: 'image/heic', mp4: 'video/mp4', m4v: 'video/mp4', mov: 'video/quicktime', mkv: 'video/x-matroska', webm: 'video/webm', '3gp': 'video/3gpp', avi: 'video/x-msvideo', opus: 'audio/ogg', ogg: 'audio/ogg', oga: 'audio/ogg', mp3: 'audio/mpeg', m4a: 'audio/mp4', aac: 'audio/aac', wav: 'audio/wav', flac: 'audio/flac', amr: 'audio/amr' };
function extOf(n) { return String(n || '').split('.').pop().toLowerCase(); }
/* sem álbum = album ''. A antiga pasta automática "Importados" deixa de existir; tipos errados são corrigidos. */
function organize() {
  var old = meta.albums.filter(function (a) { return a.id === 'a0' && a.name === 'Importados'; })[0];
  if (old) meta.albums = meta.albums.filter(function (a) { return a !== old; });
  var ids = {}; meta.albums.forEach(function (a) { ids[a.id] = true; });
  meta.items.forEach(function (i) {
    if (!ids[i.album]) i.album = '';
    if (!/^(image|video|audio)\//.test(i.mime || '') && EXT_MIME[extOf(i.name)]) { i.mime = EXT_MIME[extOf(i.name)]; i.type = i.mime.split('/')[0]; }
  });
}

/* ---------- utilidades ---------- */
function L() { return app.settings.lang || 'pt'; }
function pad(n) { return (n < 10 ? '0' : '') + n; }
function dkey(d) { return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate()); }
function parseKey(k) { var p = k.split('-'); return new Date(+p[0], +p[1] - 1, +p[2]); }
function same(a, b) { return a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth() && a.getDate() === b.getDate(); }
function fmtDate(k) {
  var p = k.split('-'), f = app.settings.dateFmt;
  if (f === 'MDY') return p[1] + '/' + p[2] + '/' + p[0];
  if (f === 'YMD') return k;
  return p[2] + '/' + p[1] + '/' + p[0];
}
function fmtBytes(b) {
  if (b < 1024) return b + ' B';
  if (b < 1048576) return (b / 1024).toFixed(0) + ' KB';
  if (b < 1073741824) return (b / 1048576).toFixed(b < 10485760 ? 1 : 0).replace('.', ',') + ' MB';
  return (b / 1073741824).toFixed(2).replace('.', ',') + ' GB';
}
function fmtTime(s) { s = Math.max(0, Math.floor(s || 0)); return Math.floor(s / 60) + ':' + pad(s % 60); }
function dayDiff(a, b) { return Math.round((Date.UTC(a.getFullYear(), a.getMonth(), a.getDate()) - Date.UTC(b.getFullYear(), b.getMonth(), b.getDate())) / 86400000); }
function toast(msg) {
  var t = $('toast');
  if (!t) { t = document.createElement('div'); t.id = 'toast'; document.body.appendChild(t); var sx = 0, sy = 0; t.addEventListener('touchstart', function (e) { sx = e.touches[0].clientX; sy = e.touches[0].clientY; }, { passive: true }); t.addEventListener('touchend', function (e) { var c = e.changedTouches[0]; if (Math.abs(c.clientX - sx) > 40 || sy - c.clientY > 30) t.classList.remove('show'); }); }
  t.textContent = msg; t.classList.add('show'); clearTimeout(t._h); t._h = setTimeout(function () { t.classList.remove('show'); }, 2600);
}
function modalHtml(html) { $('modalBox').innerHTML = html; $('modalBg').classList.add('show'); }
function closeModal() { $('modalBg').classList.remove('show'); $('modalBox').innerHTML = ''; }
function confirmBox(title, msg, okLabel, fn) {
  modalHtml('<h3>' + esc(title) + '</h3><p>' + esc(msg) + '</p><div class="actions"><button class="secondary" id="mCancel">Cancelar</button><button class="primary" id="mOk">' + esc(okLabel || 'Confirmar') + '</button></div>');
  $('mCancel').onclick = closeModal; $('mOk').onclick = function () { closeModal(); fn(); };
}
function infoBox(title, msg) {
  modalHtml('<h3>' + esc(title) + '</h3>' + (msg ? '<p>' + esc(msg) + '</p>' : '') + '<div class="actions"><button class="primary" id="mOk">OK</button></div>');
  $('mOk').onclick = closeModal;
}
function toggleEl(el, on) { if (el) el.classList.toggle('on', !!on); }
function bindToggle(rowId, tgId, key, onChange) {
  var row = $(rowId); if (!row) return;
  row.addEventListener('click', async function () {
    var nv = !app.settings[key];
    if (onChange) { var r = await onChange(nv); if (r === false) return; }
    app.settings[key] = nv; toggleEl($(tgId), nv); saveApp();
  });
}
function setChoiceIcons(container, val) {
  qa('.choice, .row[data-v]', container).forEach(function (b) {
    var on = b.getAttribute('data-v') === String(val);
    var im = qs('img', b); if (im) im.src = 'assets/icons/' + (on ? 'check-circle' : 'circle-outline') + '.svg';
    b.classList.toggle('selected', on);
  });
}

/* ---------- navegação ---------- */
var GALLERY_SCREENS = ['gallery', 'galleryMenu', 'allMedia', 'favorites', 'trash', 'albumDetail', 'selectItems', 'gallerySearch', 'photoViewer', 'videoPlayer', 'mediaDetails', 'exitConfirm', 'import', 'importProgress'];
function showScreen(id) {
  if ($('drawer')) { layer('drawerScrim', false); layer('drawer', false); layer('pickerScrim', false); layer('pickerSheet', false); }
  qa('.screen').forEach(function (x) { x.classList.remove('active'); });
  $(id).classList.add('active'); window.scrollTo(0, 0);
  syncSecure();
}
var lastSecure = null;
function syncSecure() {
  var on = !!(unlocked && app.settings.blockShots);
  if (on === lastSecure) return; lastSecure = on;
  N.call('app.secure', { on: on }).catch(function () { lastSecure = null; });
}
function topScreen() { return stack[stack.length - 1]; }
function go(id, opt) {
  if (!$(id)) return;
  if (GALLERY_SCREENS.indexOf(id) >= 0 && !unlocked) id = 'calendar';
  leave(topScreen(), id);
  if (topScreen() !== id) stack.push(id);
  showScreen(id); enter(id, opt || {});
}
function back() {
  if (stack.length <= 1) return;
  var from = stack.pop(), id = topScreen();
  leave(from, id); showScreen(id); enter(id, { back: true });
}
function replaceTop(id) { stack[stack.length - 1] = id; showScreen(id); enter(id, { keep: true }); }
function resetTo(id) { stack = ['calendar']; if (id !== 'calendar') stack.push(id); showScreen(id); enter(id, {}); }
function leave(from) {
  if (from === 'videoPlayer') stopVideo();
  if (from === 'photoViewer') { var pc = $('photoContent'); if (pc) pc.classList.remove('expanded'); }
  if (from === 'selectItems') { selectMode = false; selected = {}; }
}
window.go = go; window.back = back;

function enter(id, opt) {
  var fn = ENTER[id]; if (fn) fn(opt);
}
var ENTER = {
  calendar: function () { drawCalendar(); },
  year: function () { drawYear(); },
  eventForm: function (o) { prepareEventForm(o); },
  eventSearch: function () { runEventSearch(); },
  calendarAccounts: function () { drawCalendars(); },
  weekStart: function () { setChoiceIcons($('weekOpts'), app.settings.weekStart); },
  settings: function () { $('valWeekStart').textContent = weekName(app.settings.weekStart); },
  notifications: function () { toggleEl($('tgAlerts'), app.settings.alerts); toggleEl($('tgSound'), app.settings.sound); toggleEl($('tgVibrate'), app.settings.vibrate); },
  appearance: function () { toggleEl($('tgDark'), app.settings.dark); $('valColor').innerHTML = esc(COLOR_NAMES[app.settings.eventColor] || 'Personalizada') + ' ' + icon('chevron-right'); },
  language: function () { $('valLang').innerHTML = esc(LANG_NAMES[L()]) + ' ' + icon('chevron-right'); $('valDateFmt').innerHTML = esc(DATE_FMT_NAMES[app.settings.dateFmt]) + ' ' + icon('chevron-right'); },
  eventColor: function () { tmpColor = app.settings.eventColor; qa('#swatches button').forEach(function (b) { b.style.outline = b.getAttribute('data-c') === tmpColor ? '3px solid white' : 'none'; }); },
  languageOptions: function () { tmpVal = L(); setChoiceIcons($('languageOptions'), tmpVal); },
  dateFormatOptions: function () { tmpVal = app.settings.dateFmt; setChoiceIcons($('dateFormatOptions'), tmpVal); },
  sortOptions: function () { tmpVal = app.settings.sortBy; setChoiceIcons($('sortOptions'), tmpVal); },
  viewOptions: function () { tmpVal = app.settings.view; setChoiceIcons($('viewOptions'), tmpVal); },
  about: function () { N.call('app.info').then(function (i) { $('aboutVersion').textContent = 'Versão ' + i.versionName; }).catch(function () { }); },
  agenda: function () { drawAgenda(); },
  reminders: function () { drawReminders(); },
  eventDetails: function () { drawEventDetails(); },
  accessConfig: function () { fillAccess(); },
  security: function () { toggleEl($('tgBio'), app.settings.bio); toggleEl($('tgLockExit'), app.settings.lockOnExit); $('pinField').value = ''; },
  gallerySettings: function () { drawGallerySettings(); },
  storageSettings: function () { drawStorage(); },
  permissions: function () { drawPermissions(); },
  advanced: function () { toggleEl($('tgDynIcon'), app.settings.dynIcon !== false); },
  sharePrefs: function () { toggleEl($('togglePhoneGallery'), app.settings.phoneGallery); toggleEl($('toggleDeleteOriginal'), app.settings.deleteOriginal); },
  gallery: function () { drawGallery(); },
  allMedia: function () { drawAll(); },
  favorites: function () { drawFavs(); },
  trash: function () { drawTrash(); },
  albumDetail: function () { drawAlbum(); },
  selectItems: function (o) { selectMode = true; if (!o.back) { selected = window.__pendSel || {}; window.__pendSel = null; } drawSelect(); },
  gallerySearch: function () { runGallerySearch(); },
  mediaDetails: function () { drawMediaDetails(); },
  backup: function () { drawBackup(); },
  driveAccount: function () { drawAccount(); },
  restoreList: function () { drawRestoreList(); },
  lockScreen: function () { $('lockPin').value = ''; $('lockMsg').textContent = ''; checkLockout(true); },
  lockedOut: function () { tickLockout(); },
  pinCreate: function () { $('newPin').value = ''; $('confirmPin').value = ''; pinTarget = 'newPin'; },
  backupPassword: function () { $('backupPass1').value = ''; $('backupPass2').value = ''; $('backupUnderstand').checked = false; $('strengthLabel').textContent = 'Força da senha'; },
  restorePassword: function () { $('restorePass').value = ''; $('restorePassError').textContent = ''; }
};
var tmpVal = null, tmpColor = null, pinTarget = 'newPin';
function weekName(v) { return v === 1 ? 'Segunda-feira' : v === 6 ? 'Sábado' : 'Domingo'; }

/* ---------- calendário ---------- */
function calById(id) { return app.calendars.filter(function (c) { return c.id === id; })[0]; }
function occursOn(ev, d) {
  var b = parseKey(ev.date); if (d < b && !same(d, b)) return false;
  var r = ev.repeat || 'Não repetir';
  if (r === 'Não repetir') return same(d, b);
  if (r === 'Diariamente') return true;
  if (r === 'Semanalmente') return dayDiff(d, b) % 7 === 0;
  if (r === 'Mensalmente') return d.getDate() === b.getDate();
  if (r === 'Anualmente') return d.getDate() === b.getDate() && d.getMonth() === b.getMonth();
  return false;
}
function visibleEvent(ev) { var c = calById(ev.cal); return !c || c.on; }
function eventsOn(d) {
  return app.events.filter(function (e) { return visibleEvent(e) && occursOn(e, d); })
    .sort(function (a, b) { return (a.start || '').localeCompare(b.start || ''); });
}
function eventColor(ev) { var c = calById(ev.cal); return (c && c.color) || app.settings.eventColor; }
function drawCalendar() {
  var y = cur.getFullYear(), m = cur.getMonth(), ws = app.settings.weekStart;
  $('monthTitle').textContent = MSHORT[L()][m];
  var wk = qa('.week span'); wk.forEach(function (s, i) { s.textContent = WD[L()][(ws + i) % 7]; s.style.color = ((ws + i) % 7 === 0) ? 'var(--red)' : ''; });
  var first = (new Date(y, m, 1).getDay() - ws + 7) % 7, n = new Date(y, m + 1, 0).getDate(), g = $('days');
  g.innerHTML = '';
  var today = new Date();
  for (var i = 0; i < 42; i++) {
    var day = i - first + 1, valid = day > 0 && day <= n, dt = new Date(y, m, day);
    var num = valid ? day : day < 1 ? new Date(y, m, 0).getDate() + day : day - n;
    var b = document.createElement('button');
    b.className = 'day ' + (!valid ? 'dim ' : '') + (dt.getDay() === 0 ? 'sun ' : '') + (same(dt, sel) ? 'sel ' : '') + (same(dt, today) ? 'today' : '');
    b.textContent = num; b.setAttribute('data-k', dkey(dt));
    if (eventsOn(dt).length) { var dot = document.createElement('i'); dot.className = 'eventdot'; b.appendChild(dot); }
    g.appendChild(b);
  }
  var pt = $('addPillText'); if (pt) pt.textContent = (app.settings.lang === 'en' ? 'Add on ' : 'Adic. em ') + sel.getDate() + (app.settings.lang === 'pt' || !app.settings.lang ? ' de ' : ' ') + MSHORT[L()][sel.getMonth()].toLowerCase();
  var tn = $('todayNum'); if (tn) tn.textContent = new Date().getDate();
  $('bigdate').textContent = sel.getDate();
  $('weekday').textContent = WD[L()][sel.getDay()] + '.';
  var evs = eventsOn(sel), box = $('dayEvents');
  box.innerHTML = evs.length ? evs.map(function (e) { return '<div class="hint evline" data-id="' + e.id + '"><span style="display:inline-block;width:8px;height:8px;border-radius:50%;background:' + eventColor(e) + ';margin-right:7px"></span>' + esc(e.start || '') + ' ' + esc(e.title) + '</div>'; }).join('') : '<div class="hint" id="dayHint">Nenhum evento para este dia.</div>';
}
function prepareEventForm(o) {
  var sel2 = $('evCal'); sel2.innerHTML = app.calendars.map(function (c) { return '<option value="' + c.id + '">' + esc(c.name) + '</option>'; }).join('');
  if (o && o.keep && editingId) {
    var e = app.events.filter(function (x) { return x.id === editingId; })[0] || {};
    $('eventFormTitle').textContent = 'Editar evento';
    $('eventName').value = e.title || ''; $('eventDate').value = e.date || dkey(sel); $('evStart').value = e.start || '09:00'; $('evEnd').value = e.end || '10:00';
    $('evPlace').value = e.place || ''; $('evRepeat').value = e.repeat || 'Não repetir'; $('evReminder').value = e.reminder || 'Sem lembrete'; $('evNotes').value = e.notes || ''; $('evCal').value = e.cal || app.calendars[0].id;
  } else {
    editingId = null; $('eventFormTitle').textContent = 'Novo evento';
    $('eventName').value = ''; $('eventDate').value = dkey(sel); $('evStart').value = '09:00'; $('evEnd').value = '10:00'; $('evPlace').value = ''; $('evRepeat').value = 'Não repetir'; $('evReminder').value = 'Na hora'; $('evNotes').value = ''; $('evCal').value = app.calendars[0].id;
  }
}
function saveEvent() {
  var title = $('eventName').value.trim(), date = $('eventDate').value;
  if (!title) { toast('Informe o título do evento.'); return; }
  if (!date) { toast('Informe a data.'); return; }
  if ($('evEnd').value && $('evStart').value && $('evEnd').value < $('evStart').value) { toast('O término deve ser depois do início.'); return; }
  var ev = { id: editingId || uid('e'), title: title, date: date, start: $('evStart').value, end: $('evEnd').value, place: $('evPlace').value.trim(), repeat: $('evRepeat').value, reminder: $('evReminder').value, notes: $('evNotes').value.trim(), cal: $('evCal').value };
  if (editingId) { app.events = app.events.map(function (x) { return x.id === editingId ? ev : x; }); } else app.events.push(ev);
  sel = parseKey(date); cur = new Date(sel.getFullYear(), sel.getMonth(), 1);
  saveApp(); scheduleReminders(); editingId = null;
  stack = ['calendar']; showScreen('calendar'); drawCalendar(); toast('Salvo');
}
function openEvent(id, dateKey) {
  detailEv = id; detailDate = dateKey || null; go('eventDetails');
}
function offsetMin(r) { return r === '5 minutos antes' ? 5 : r === '30 minutos antes' ? 30 : r === '1 hora antes' ? 60 : r === '1 dia antes' ? 1440 : r === 'Na hora' ? 0 : -1; }
function drawEventDetails() {
  var e = app.events.filter(function (x) { return x.id === detailEv; })[0];
  if (!e) { back(); return; }
  var c = calById(e.cal);
  $('detailEventTitle').textContent = e.title;
  $('detailEventDate').textContent = fmtDate(detailDate || e.date) + ' · ' + (e.start || '') + (e.end ? ' – ' + e.end : '');
  $('detPlace').textContent = 'Local: ' + (e.place || '—');
  $('detCal').textContent = 'Calendário: ' + (c ? c.name : '—');
  $('detRepeat').textContent = 'Repetição: ' + (e.repeat || 'Não repetir');
  $('detReminder').textContent = 'Lembrete: ' + (e.reminder || 'Sem lembrete');
  $('detNotes').textContent = 'Notas: ' + (e.notes || '—');
}
function nextOccurrences(daysAhead, onlyReminders) {
  var out = [], start = new Date(); start.setHours(0, 0, 0, 0);
  for (var i = 0; i < daysAhead; i++) {
    var d = new Date(start.getFullYear(), start.getMonth(), start.getDate() + i);
    eventsOn(d).forEach(function (e) { if (!onlyReminders || offsetMin(e.reminder) >= 0) out.push({ e: e, d: d }); });
  }
  return out;
}
function relDay(d) { var n = dayDiff(d, new Date()); return n === 0 ? 'Hoje' : n === 1 ? 'Amanhã' : fmtDate(dkey(d)); }
function drawAgenda() {
  var list = nextOccurrences(30, false);
  $('agendaList').innerHTML = list.length ? list.map(function (o) { return '<div class="row evline" data-id="' + o.e.id + '" data-d="' + dkey(o.d) + '">' + esc(relDay(o.d)) + ' · ' + esc(o.e.start || '') + ' · ' + esc(o.e.title) + '</div>'; }).join('') : '<div class="empty">' + icon('list') + '<b>Nenhum evento nos próximos 30 dias</b></div>';
}
function drawReminders() {
  var list = nextOccurrences(60, true);
  $('remindersList').innerHTML = list.length ? list.map(function (o) { return '<div class="row evline" data-id="' + o.e.id + '" data-d="' + dkey(o.d) + '">' + esc(relDay(o.d)) + ' · ' + esc(o.e.start || '') + ' · ' + esc(o.e.title) + '</div>'; }).join('') : '<div class="empty">' + icon('clock') + '<b>Nenhum lembrete programado</b></div>';
}
function runEventSearch() {
  var q = ($('evSearchInput').value || '').trim().toLowerCase(), box = $('evSearchResults');
  if (!q) { box.innerHTML = '<div class="empty">' + icon('search') + '<b>Pesquise seus compromissos</b></div>'; return; }
  var r = app.events.filter(function (e) { return (e.title + ' ' + (e.place || '') + ' ' + (e.notes || '')).toLowerCase().indexOf(q) >= 0; }).sort(function (a, b) { return a.date.localeCompare(b.date); });
  box.innerHTML = r.length ? r.map(function (e) { return '<div class="row evline" data-id="' + e.id + '" data-d="' + e.date + '">' + esc(fmtDate(e.date)) + ' · ' + esc(e.start || '') + ' · ' + esc(e.title) + '</div>'; }).join('') : '<div class="empty">' + icon('search') + '<b>Nenhum resultado</b></div>';
}
function drawYear() {
  var y = cur.getFullYear(), ws = app.settings.weekStart, today = new Date(), out = '';
  var yt = $('yearTitle'); if (yt) yt.textContent = y;
  var ytn = qs('#yearToday span'); if (ytn) ytn.textContent = today.getDate();
  var hdr = '';
  for (var w = 0; w < 7; w++) { var wd = (ws + w) % 7; hdr += '<span class="wd' + (wd === 0 ? ' sun' : '') + '">' + WD[L()][wd].charAt(0) + '</span>'; }
  for (var m = 0; m < 12; m++) {
    var first = (new Date(y, m, 1).getDay() - ws + 7) % 7, n = new Date(y, m + 1, 0).getDate(), cells = '';
    for (var i = 0; i < first; i++) cells += '<span class="ymd blank"></span>';
    for (var d = 1; d <= n; d++) {
      var dt = new Date(y, m, d), c = 'ymd';
      if (dt.getDay() === 0) c += ' sun';
      if (same(dt, today)) c += ' today'; else if (eventsOn(dt).length) c += ' ev';
      cells += '<span class="' + c + '">' + d + '</span>';
    }
    var curM = (today.getFullYear() === y && today.getMonth() === m) ? ' cur' : '';
    out += '<div class="ymonth' + curM + '" id="ym' + m + '" data-m="' + m + '"><div class="ym-title"><span>' + MSHORT[L()][m].toLowerCase() + '</span></div><div class="ym-grid">' + hdr + cells + '</div></div>';
  }
  $('yearGrid').innerHTML = out;
}
/* ---------- menu lateral e seletor de mês/ano ---------- */
var pickY = 0, pickMode = 'months', pickStart = 0;
function layer(id, open) { var e = $(id); if (e) e.classList.toggle('open', open); }
function openDrawer() { drawDrawerCals(); layer('drawerScrim', true); layer('drawer', true); }
function closeDrawer() { layer('drawerScrim', false); layer('drawer', false); }
function drawDrawerCals() {
  var box = $('drawerCals'); if (!box) return;
  box.innerHTML = app.calendars.map(function (c) {
    return '<button class="drawer-item cal' + (c.on ? '' : ' off') + '" data-cal="' + c.id + '" style="--c:' + esc(c.color) + '" aria-pressed="' + (c.on ? 'true' : 'false') + '">' + (c.on ? drawerCalOn : drawerCalOff) + '<span>' + esc(c.name) + '</span></button>';
  }).join('');
}
var drawerCalOn = '', drawerCalOff = '';
function openPicker() { pickY = cur.getFullYear(); pickMode = 'months'; pickStart = pickY - 1; drawPicker(); layer('pickerScrim', true); layer('pickerSheet', true); }
function closePicker() { layer('pickerScrim', false); layer('pickerSheet', false); }
function drawPicker() {
  var mo = $('pickerMonths'), ye = $('pickerYears'), rg = $('pickerRange');
  var isM = pickMode === 'months';
  mo.classList.toggle('open', isM); mo.classList.toggle('hidden', !isM);
  ye.classList.toggle('open', !isM); ye.classList.toggle('hidden', isM);
  rg.classList.toggle('up', !isM);
  rg.firstElementChild.textContent = isM ? String(pickY) : pickStart + ' – ' + (pickStart + 11);
  mo.innerHTML = MSHORT[L()].map(function (m, i) { return '<button class="pk' + (pickY === cur.getFullYear() && i === cur.getMonth() ? ' sel' : '') + '" data-m="' + i + '">' + m.toLowerCase() + '</button>'; }).join('');
  var yh = ''; for (var k = 0; k < 12; k++) { var yy = pickStart + k; yh += '<button class="pk' + (yy === cur.getFullYear() ? ' sel' : '') + '" data-y="' + yy + '">' + yy + '</button>'; }
  ye.innerHTML = yh;
}
function drawCalendars() {
  $('calList').innerHTML = app.calendars.map(function (c) {
    return '<button class="row" data-cal="' + c.id + '"><span class="color-dot" aria-hidden="true" style="background:' + c.color + '"></span> ' + esc(c.name) + ' <span class="toggle' + (c.on ? ' on' : '') + '"></span></button>';
  }).join('') + '<button class="row" id="btnNewCal">' + icon('plus') + ' Adicionar calendário</button>';
}
var reminderTimer = 0;
function scheduleReminders() {
  clearTimeout(reminderTimer);
  reminderTimer = setTimeout(function () {
    var now = Date.now(), alarms = [];
    if (app.settings.alerts) {
      for (var i = 0; i < 60 && alarms.length < 150; i++) {
        var d = new Date(); d = new Date(d.getFullYear(), d.getMonth(), d.getDate() + i);
        eventsOn(d).forEach(function (e) {
          var off = offsetMin(e.reminder); if (off < 0) return;
          var hm = (e.start || '09:00').split(':'), t = new Date(d.getFullYear(), d.getMonth(), d.getDate(), +hm[0], +hm[1]).getTime() - off * 60000;
          if (t > now) alarms.push({ t: t, title: e.title, text: (e.start || '') + (e.place ? ' · ' + e.place : ''), id: e.id });
        });
      }
    }
    alarms.sort(function (a, b) { return a.t - b.t; });
    N.call('rem.set', { alarms: alarms.slice(0, 150), sound: app.settings.sound, vibrate: app.settings.vibrate }).catch(function () { });
  }, 300);
}

/* ---------- acesso, PIN e biometria ---------- */
function fillAccess() {
  var g = app.gesture, d = new Date();
  $('cfgMonth').innerHTML = MONTHS[L()].map(function (m, i) { return '<option value="' + i + '">' + m + '</option>'; }).join('');
  $('cfgYear').value = g.year != null ? g.year : d.getFullYear();
  $('cfgMonth').value = g.month != null ? g.month : d.getMonth();
  $('cfgDay').value = g.day != null ? g.day : d.getDate();
  $('cfgTaps').value = g.taps || 7;
}
function saveAccess() {
  var y = +$('cfgYear').value, m = +$('cfgMonth').value, d = +$('cfgDay').value, t = +$('cfgTaps').value;
  if (!(y >= 1990 && y <= 2100)) { toast('Ano inválido.'); return; }
  var max = new Date(y, m + 1, 0).getDate();
  if (!(d >= 1 && d <= max)) { toast('Esse mês tem ' + max + ' dias.'); return; }
  if (!(t >= 1 && t <= 30)) { toast('Use de 1 a 30 toques.'); return; }
  app.gesture = { year: y, month: m, day: d, taps: t }; saveApp(); toast('Salvo'); back();
}
function isGestureDay(d) { var g = app.gesture; return g.year != null && d.getFullYear() === g.year && d.getMonth() === g.month && d.getDate() === g.day; }
function lockLeft() { return Math.max(0, Math.ceil((app.sec.lockUntil - Date.now()) / 1000)); }
function checkLockout(silent) { if (lockLeft() > 0) { if (!silent) go('lockedOut'); return true; } return false; }
function tickLockout() {
  var el = $('lockLeft'); var t = setInterval(function () {
    if (topScreen() !== 'lockedOut') { clearInterval(t); return; }
    var s = lockLeft(); el.textContent = s + ' segundos';
    if (s <= 0) { clearInterval(t); back(); }
  }, 500); el.textContent = lockLeft() + ' segundos';
}
async function verifyPin(pin) {
  if (lockLeft() > 0) return { ok: false, locked: true };
  var r = await N.call('pin.verify', { pin: pin });
  if (r.ok) { app.sec.fails = 0; saveApp(); return { ok: true }; }
  app.sec.fails++;
  if (app.sec.fails >= 5) { var mult = Math.min(8, Math.pow(2, Math.floor(app.sec.fails / 5) - 1)); app.sec.lockUntil = Date.now() + 30000 * mult; app.sec.fails = app.sec.fails; }
  saveApp();
  return { ok: false, left: Math.max(0, 5 - (app.sec.fails % 5 || 5)), locked: lockLeft() > 0 };
}
function askPin(title, msg, onOk) {
  if (lockLeft() > 0) { go('lockedOut'); return; }
  var bio = app.settings.bio;
  modalHtml('<h3>' + esc(title) + '</h3><p>' + esc(msg) + '</p><input class="field" id="tryPin" type="password" inputmode="numeric" maxlength="8" placeholder="PIN"><div class="actions"><button class="secondary" id="mCancel">Cancelar</button><button class="primary" id="mOk">Continuar</button></div>' + (bio ? '<button class="secondary full" id="mBio">Usar biometria</button>' : ''));
  var inp = $('tryPin'); setTimeout(function () { try { inp.focus(); } catch (e) { } }, 100);
  $('mCancel').onclick = closeModal;
  async function submit() {
    var r = await verifyPin(inp.value); inp.value = '';
    if (r.ok) { closeModal(); onOk(); }
    else if (r.locked) { closeModal(); go('lockedOut'); }
    else { inp.placeholder = 'PIN incorreto · restam ' + r.left; }
  }
  $('mOk').onclick = submit; inp.addEventListener('keydown', function (e) { if (e.key === 'Enter') submit(); });
  if (bio) $('mBio').onclick = async function () { try { var b = await N.call('bio.prompt'); if (b.ok) { app.sec.fails = 0; closeModal(); onOk(); } } catch (e) { toast('Biometria não disponível.'); } };
}
function openGallery() { homeLimit = PAGE; unlocked = true; needLock = false; resetTo('gallery'); refreshHave().then(redrawGalleryNow); }
function tryOpenGallery() {
  if (!app.sec.hasPin) return;
  askPin('Confirmar identidade', 'Digite seu PIN para continuar.', openGallery);
}
function lockGallery() {
  var was = unlocked; unlocked = false; syncSecure(); if (typeof xferHide === 'function') xferHide(); needLock = false; selectMode = false; selected = {}; stopVideo();
  var pc = $('photoContent'); if (pc) pc.innerHTML = '';
  stack = ['calendar']; showScreen('calendar'); drawCalendar();
  if (was) maybeAutoBackup();
}
function exitGallery(confirmed) { if (confirmed) lockGallery(); else go('exitConfirm'); }
window.exitGallery = exitGallery;
async function savePinFlow(newPin) {
  await N.call('pin.set', { pin: newPin }); app.sec.hasPin = true; app.sec.fails = 0; app.sec.lockUntil = 0; saveApp();
}
function pinDigit(k) {
  var e = $(pinTarget); if (!e) return;
  if (k === 'back') e.value = e.value.slice(0, -1); else if (e.value.length < 8) e.value += k;
}
function saveNewPin() {
  var a = $('newPin').value, b = $('confirmPin').value;
  if (!/^\d{4,8}$/.test(a)) { toast('Use de 4 a 8 dígitos.'); return; }
  if (a !== b) { toast('A confirmação é diferente.'); return; }
  var run = async function () { await savePinFlow(a); toast('PIN atualizado'); stack = stack.filter(function (x) { return x !== 'pinCreate'; }); showScreen(topScreen()); enter(topScreen(), { back: true }); };
  if (app.sec.hasPin && !pinVerified) askPin('Confirmar PIN atual', 'Digite o PIN atual para trocar.', function () { pinVerified = true; run(); }); else run();
}
var pinVerified = false;

/* ---------- galeria ---------- */
function liveItems() { return meta.items.filter(function (i) { return !i.trashed; }); }
function albumById(id) { return meta.albums.filter(function (a) { return a.id === id; })[0]; }
function itemById(id) { return meta.items.filter(function (i) { return i.id === id; })[0]; }
function filterItems(list) { var t = { Fotos: 'image', 'Vídeos': 'video', 'Áudios': 'audio' }[galleryFilter]; return list.filter(function (i) { return !t || i.type === t; }); }
function looseItems() { return liveItems().filter(function (i) { return !i.album; }); }
function looseList() { return sortItems(filterItems(looseItems())); }
var PAGE = 9, homeLimit = PAGE;
function isCloud(i) { return !!localSet && !localSet[i.id]; }
function mediaInner(i, big) { return (i.type === 'audio' ? (big ? '<span class="audiotag">' + PL_NOTE + '<b class="atn">' + esc(i.name) + '</b><small class="atm">' + fmtDate(dkey(new Date(i.added || Date.now()))) + ' · ' + fmtBytes(i.size) + '</small><i class="atren" data-ren="' + i.id + '" role="button" aria-label="Renomear"><img src="assets/sheet/ic/editar.png" alt=""></i></span>' : '<span class="audiotag">' + PL_NOTE + '<small>' + esc(extOf(i.name).toUpperCase()) + '</small></span>') : '<img class="thumb" loading="lazy" src="' + thumbUrl(i.id) + '" alt="">') + (isCloud(i) ? '<img class="cloudb" src="assets/icons/g-cloud.png" alt="No Drive">' : ''); }
function sortItems(list) {
  var s = app.settings.sortBy, a = list.slice();
  a.sort(function (x, y) { return s === 'old' ? x.added - y.added : s === 'name' ? x.name.localeCompare(y.name) : s === 'size' ? y.size - x.size : y.added - x.added; });
  if (app.settings.videosFirst) a.sort(function (x, y) { return (y.type === 'video') - (x.type === 'video'); });
  return a;
}
function tileHtml(i, opts) {
  var chk = opts && opts.check ? '<input type="checkbox" class="chk"' + (selected[i.id] ? ' checked' : '') + ' tabindex="-1">' : '';
  return '<button class="media ' + (i.type === 'video' ? 'video' : '') + '" data-id="' + i.id + '" title="' + esc(i.name) + '">' + mediaInner(i, true) + chk + '</button>';
}
function renderGrid(el, list, opts) {
  var v = app.settings.view;
  el.style.gridTemplateColumns = v === 'l' ? 'repeat(2,1fr)' : v === 'list' ? '1fr' : '';
  if (v === 'list') {
    el.innerHTML = list.map(function (i) { return '<button class="row" data-id="' + i.id + '" style="margin:3px 0"><span class="media ' + (i.type === 'video' ? 'video' : '') + '" style="width:52px;height:52px;flex:none;border-radius:8px">' + mediaInner(i) + '</span><span>' + esc(i.name) + '<span class="sub">' + fmtBytes(i.size) + '</span></span>' + ((opts && opts.check) ? '<input type="checkbox" class="chk" style="position:static;margin-left:auto"' + (selected[i.id] ? ' checked' : '') + ' tabindex="-1">' : '') + '</button>'; }).join('');
  } else el.innerHTML = list.map(function (i) { return tileHtml(i, opts); }).join('');
}
function drawGallery() {
  var items = liveItems();
  $('albums').innerHTML = meta.albums.map(function (a) {
    var its = items.filter(function (i) { return i.album === a.id; }), c = its.filter(function (i) { return i.type !== 'audio'; }).pop();
    return '<button class="album" data-album="' + a.id + '"><div class="cover">' + (c ? '<img class="thumb" src="' + thumbUrl(c.id) + '" alt="">' : icon('image')) + '</div><div class="albuminfo"><b>' + esc(a.name) + '</b><small>' + its.length + ' itens</small></div></button>';
  }).join('');
  var loose = looseList();
  renderGrid($('recent'), loose.slice(0, homeLimit));
  $('btnMore').style.display = loose.length > homeLimit ? '' : 'none';
  $('btnMore').textContent = 'Mostrar mais (' + (loose.length - homeLimit) + ')';
  $('btnLooseSelect').style.display = loose.length ? '' : 'none';
  $('looseEmpty').style.display = loose.length ? 'none' : 'block';
  $('albumsEmpty').style.display = meta.albums.length ? 'none' : 'block';
  qa('.tab').forEach(function (t) { t.classList.toggle('active', t.textContent.trim() === galleryFilter); });
}
function drawAll() {
  var list = sortItems(filterItems(liveItems()));
  ctxIds = list.map(function (i) { return i.id; });
  renderGrid($('allGrid'), list); $('allEmpty').style.display = list.length ? 'none' : 'block';
}
function drawFavs() {
  var list = sortItems(liveItems().filter(function (i) { return i.fav; }));
  ctxIds = list.map(function (i) { return i.id; });
  renderGrid($('favGrid'), list); $('favEmpty').style.display = list.length ? 'none' : 'block';
}
function drawAlbum() {
  var a = albumById(curAlbum); if (!a) { back(); return; }
  $('albumTitle').textContent = a.name;
  var list = sortItems(liveItems().filter(function (i) { return i.album === a.id; }));
  ctxIds = list.map(function (i) { return i.id; });
  renderGrid($('albumGrid'), list); $('albumEmpty').style.display = list.length ? 'none' : 'block';
}
function drawTrash() {
  var list = meta.items.filter(function (i) { return i.trashed; }).sort(function (a, b) { return b.trashed - a.trashed; });
  renderGrid($('trashGrid'), list); $('trashEmpty').style.display = list.length ? 'none' : 'block';
}
function selectScope() { var prev = stack[stack.length - 2]; if (prev === 'allMedia' || prev === 'favorites') return liveItems(); return stack.indexOf('albumDetail') >= 0 ? liveItems().filter(function (i) { return i.album === curAlbum; }) : looseItems(); }
async function shareItems(ids) {
  if (!ids.length) { toast('Selecione ao menos um item.'); return; }
  if (vid) vid.pause();
  modalHtml('<h3>Preparando</h3><p>' + ids.length + (ids.length === 1 ? ' arquivo' : ' arquivos') + ' para compartilhar…</p>');
  try { await N.call('vault.share', { ids: ids, names: ids.map(function (id) { var it = itemById(id); return it ? it.name : 'arquivo'; }) }); closeModal(); }
  catch (e) { closeModal(); infoBox('Não foi possível compartilhar', 'Confira o espaço livre e tente de novo.'); }
}
function drawSelect() {
  var list = sortItems(selectScope()), box = $('selectGrid');
  renderGrid(box, list, { check: true });
  var n = Object.keys(selected).length; $('selTitle').textContent = n ? n + ' selecionados' : 'Selecionar itens'; if ($('btnSelAll')) { var sc0 = selectScope(); $('btnSelAll').textContent = (sc0.length && sc0.every(function (x) { return selected[x.id]; })) ? 'Limpar' : 'Selecionar todos'; } if ($('selBar')) $('selBar').classList.toggle('off', !n); if ($('btnSelDet')) $('btnSelDet').style.display = n === 1 ? '' : 'none';
}
function runGallerySearch() {
  var q = ($('gallerySearchInput').value || '').trim().toLowerCase(), r = $('searchResults'), g = $('searchGrid');
  if (!q) { r.textContent = 'Digite para buscar'; g.innerHTML = ''; return; }
  var f = liveItems().filter(function (i) { return i.name.toLowerCase().indexOf(q) >= 0; });
  var al = meta.albums.filter(function (a) { return a.name.toLowerCase().indexOf(q) >= 0; });
  ctxIds = f.map(function (i) { return i.id; });
  r.textContent = (f.length + al.length) ? f.length + ' arquivo(s) e ' + al.length + ' álbum(ns) encontrado(s)' : 'Nenhum resultado encontrado';
  g.innerHTML = '';
  renderGrid(g, f);
  if (al.length) g.insertAdjacentHTML('afterbegin', '');
}
function setFilter(f, el) { galleryFilter = f; homeLimit = PAGE; drawGallery(); if (topScreen() === 'allMedia') drawAll(); }
window.setFilter = setFilter; window.resetToGallery = resetToGallery;
function drawGallerySettings() {
  toggleEl($('tgLockExit2'), app.settings.lockOnExit);
  toggleEl($('tgVideosFirst'), app.settings.videosFirst); toggleEl($('tgConfirmDel'), app.settings.confirmDelete); toggleEl($('tgShots'), app.settings.blockShots);
  $('valSort').innerHTML = esc(SORT_NAMES[app.settings.sortBy]) + ' ' + icon('chevron-right');
  $('valView').innerHTML = esc(VIEW_NAMES[app.settings.view]) + ' ' + icon('chevron-right');
}
async function drawStorage() {
  var ph = 0, vd = 0;
  var au = 0; meta.items.forEach(function (i) { if (i.type === 'video') vd += i.size; else if (i.type === 'audio') au += i.size; else ph += i.size; });
  $('stUsed').textContent = fmtBytes(ph + vd + au);
  var cl = 0; meta.items.forEach(function (i) { if (localSet && !localSet[i.id]) cl += i.size; }); if ($('stCloud')) $('stCloud').textContent = cl ? 'Só no Drive (fora do aparelho): ' + fmtBytes(cl) : 'Todos os arquivos estão no aparelho.';
  $('stSplit').textContent = 'Fotos: ' + fmtBytes(ph) + ' · Vídeos: ' + fmtBytes(vd) + ' · Áudios: ' + fmtBytes(au);
  try { var s = await N.call('storage.info'); $('stFree').textContent = 'Espaço livre no aparelho: ' + fmtBytes(s.free); var tot = ph + vd + au + s.free; $('stBar').style.width = Math.min(100, Math.round((ph + vd + au) * 100 / Math.max(1, tot))) + '%'; } catch (e) { }
}
function pickAlbumModal(title, onPick) {
  modalHtml('<h3>' + esc(title) + '</h3><select class="field" id="destAlbum">' + meta.albums.map(function (a) { return '<option value="' + a.id + '">' + esc(a.name) + '</option>'; }).join('') + '<option value="+">+ Novo álbum</option><option value="">Sem álbum</option></select><input class="field" id="destNew" placeholder="Nome do novo álbum"><div class="actions"><button class="secondary" id="mCancel">Cancelar</button><button class="primary" id="mOk">Mover</button></div>');
  var sync = function () { $('destNew').style.display = $('destAlbum').value === '+' ? '' : 'none'; };
  $('destAlbum').onchange = sync; sync();
  $('mCancel').onclick = closeModal;
  $('mOk').onclick = function () {
    var v = $('destAlbum').value;
    if (v === '+') { var n = $('destNew').value.trim(); if (!n) { toast('Digite o nome do álbum.'); return; } v = uid('a'); meta.albums.push({ id: v, name: n }); }
    closeModal(); onPick(v);
  };
}
function modal(type) {
  if (type === 'newAlbum') {
    modalHtml('<h3>Criar álbum</h3><label class="label">Nome do álbum<input class="field" id="newAlbumName" placeholder="Ex.: Viagens"></label><div class="actions"><button class="secondary" id="mCancel">Cancelar</button><button class="primary" id="mOk">Criar álbum</button></div>');
    $('mCancel').onclick = closeModal;
    $('mOk').onclick = function () { var n = $('newAlbumName').value.trim(); if (!n) return; meta.albums.push({ id: uid('a'), name: n }); saveMeta(); closeModal(); drawGallery(); toast('Salvo'); };
  } else if (type === 'albumOptions') {
    var a = albumById(curAlbum);
    modalHtml('<h3>Opções do álbum</h3><button class="row" id="mRen">' + icon('edit') + ' Renomear álbum</button>' + '<button class="row danger" id="mDel">' + icon('trash') + ' Excluir álbum</button>' + '<button class="secondary full" id="mCancel">Fechar</button>');
    $('mCancel').onclick = closeModal;
    $('mRen').onclick = function () {
      modalHtml('<h3>Renomear álbum</h3><input class="field" id="fieldRenameAlbum" value="' + esc(a.name) + '"><div class="actions"><button class="secondary" id="mCancel">Cancelar</button><button class="primary" id="mOk">Salvar</button></div>');
      $('mCancel').onclick = closeModal; $('mOk').onclick = function () { var n = $('fieldRenameAlbum').value.trim(); if (n) { a.name = n; saveMeta(); } closeModal(); drawAlbum(); };
    };
    if ($('mDel')) $('mDel').onclick = function () {
      confirmBox('Excluir álbum?', 'As mídias deste álbum também serão removidas (vão para a lixeira).', 'Excluir álbum', function () {
        meta.items.forEach(function (i) { if (i.album === curAlbum && !i.trashed) { i.trashed = Date.now(); i.fav = false; } });
        meta.albums = meta.albums.filter(function (x) { return x.id !== curAlbum; }); saveMeta(); resetToGallery(); toast('Salvo');
      });
    };
  } else if (type === 'mediaOptions') {
    var it = itemById(curId);
    modalHtml('<h3>Opções da mídia</h3><button class="row" id="mFav">' + icon('star') + ' ' + (it && it.fav ? 'Desfavoritar' : 'Favoritar') + '</button><button class="row" id="mDet">' + icon('info') + ' Detalhes</button><button class="row" id="mMove">' + icon('folder') + ' Mover para álbum</button><button class="row" id="mSave">' + icon('download') + ' Salvar no celular</button><button class="row danger" id="mTrash">' + icon('trash') + ' Mover para lixeira</button><button class="secondary full" id="mCancel">Cancelar</button>');
    $('mCancel').onclick = closeModal;
    $('mFav').onclick = function () { closeModal(); toggleFav(curId); };
    $('mDet').onclick = function () { closeModal(); go('mediaDetails'); };
    $('mMove').onclick = function () { closeModal(); pickAlbumModal('Mover para álbum', function (v) { var x = itemById(curId); if (x) { x.album = v; saveMeta(); toast('Salvo'); } }); };
    $('mSave').onclick = function () { closeModal(); exportItems([curId]); };
    $('mTrash').onclick = function () { closeModal(); trashItems([curId], true); };
  }
}
window.modal = modal;
function resetToGallery() { stack = ['calendar']; stack.push('gallery'); showScreen('gallery'); enter('gallery', {}); }
function toggleFav(id) {
  var it = itemById(id); if (!it) return; it.fav = !it.fav; saveMeta(); toast(it.fav ? 'Favorito atualizado' : 'Removido dos favoritos');
  if (topScreen() === 'photoViewer') $('photoFavTxt').textContent = it.fav ? 'Desfavoritar' : 'Favoritar';
}
function trashItems(ids, fromViewer) {
  var go2 = function () {
    ids.forEach(function (id) { var it = itemById(id); if (it) { it.trashed = Date.now(); it.fav = false; } });
    saveMeta(); selected = {};
    toast('Movido para a lixeira');
    if (fromViewer) { var i = ctxIds.indexOf(curId); ctxIds = ctxIds.filter(function (x) { return ids.indexOf(x) < 0; }); if (ctxIds.length) { openMedia(ctxIds[Math.min(i, ctxIds.length - 1)], null, true); } else { back(); } }
    else { var t = topScreen(); enter(t, { back: true }); }
  };
  if (app.settings.confirmDelete) confirmBox('Excluir itens?', ids.length > 1 ? 'Os itens serão movidos para a lixeira.' : 'O item será movido para a lixeira.', 'Mover para lixeira', go2); else go2();
}
/* devolver para o telefone */
var exporting = false;
async function exportItems(ids) {
  if (exporting || !ids.length) return;
  if (!(await ensureAccess('Permitir salvar no celular', 'Para gravar o arquivo no telefone, libere o acesso a todos os arquivos.', 'Cancelar'))) return;
  exporting = true; if (vid) vid.pause();
  var ok = [], dirs = [], failed = 0, stop = false;
  for (var i = 0; i < ids.length && !stop; i++) {
    var it = itemById(ids[i]); if (!it) continue;
    modalHtml('<h3>Salvando no celular</h3><p>' + (i + 1) + ' de ' + ids.length + ' · ' + esc(it.name) + '</p>' + (ids.length > 1 ? '<div class="actions"><button class="secondary" id="mStop">Parar</button></div>' : ''));
    if ($('mStop')) $('mStop').onclick = function () { stop = true; this.textContent = 'Parando…'; };
    try { var r = await N.call('vault.export', { id: it.id, name: it.name }); ok.push(it.id); if (dirs.indexOf(r.path) < 0) dirs.push(r.path); } catch (e) { failed++; }
  }
  exporting = false; closeModal();
  if (!unlocked) return;
  if (!ok.length) { if (failed) infoBox('Não foi possível salvar', 'Nada foi retirado do cofre. Confira o espaço livre e a permissão de arquivos.'); return; }
  modalHtml('<h3>Salvo no celular</h3><p>' + ok.length + (ok.length === 1 ? ' arquivo em ' : ' arquivos em ') + esc(dirs.join(', ')) + '.' + (failed ? ' ' + failed + ' não puderam ser salvos e continuam no cofre.' : '') + '</p><div class="actions"><button class="secondary" id="mCancel">Manter no cofre</button><button class="primary" id="mOk">Tirar do cofre</button></div>');
  var done = function () { selected = {}; if (topScreen() === 'selectItems') drawSelect(); };
  $('mCancel').onclick = function () { closeModal(); done(); };
  $('mOk').onclick = async function () {
    closeModal();
    var t = topScreen(), pos = ctxIds.indexOf(curId);
    if (t === 'videoPlayer') stopVideo();
    await deleteForever(ok);
    ctxIds = ctxIds.filter(function (x) { return ok.indexOf(x) < 0; });
    selected = {};
    if (t === 'photoViewer' || t === 'videoPlayer' || t === 'mediaDetails') back(); else enter(t, { back: true });
    toast('Retirado do cofre');
  };
}
async function deleteForever(ids) {
  for (var i = 0; i < ids.length; i++) { try { await N.call('vault.delete', { id: ids[i] }); } catch (e) { } }
  meta.items = meta.items.filter(function (x) { return ids.indexOf(x.id) < 0; }); saveMeta();
}
function purgeOld() {
  var lim = Date.now() - 30 * 86400000, old = meta.items.filter(function (i) { return i.trashed && i.trashed < lim; }).map(function (i) { return i.id; });
  if (old.length) deleteForever(old);
}

/* abrir mídia */
var localSet = null, dlBusy = false;
function offloadOn() { return app.settings.driveOffload !== false; }
async function refreshHave() { try { var r = await N.call('vault.have'); localSet = {}; (r.ids || []).forEach(function (x) { localSet[x] = true; }); } catch (e) { } }
function redrawGalleryNow() { var t = topScreen(); if (t === 'gallery') drawGallery(); else if (t === 'allMedia') drawAll(); }
async function fetchFromDrive(id) {
  if (dlBusy) { toast('Aguarde o download atual terminar.'); return false; }
  dlBusy = true; toast('Baixando do Drive…');
  try { await N.call('drive.fetch', { id: id }); if (localSet) localSet[id] = true; return true; }
  catch (e) { toast(e.code === 'NO_NET' ? 'Sem internet para baixar do Drive.' : e.code === 'AUTH' ? 'Conecte a conta Google novamente.' : (e.message || 'Não foi possível baixar do Drive.')); return false; }
  finally { dlBusy = false; }
}
function dlProg(p) { return; }
function dlProgOld(p) { if (p.totalBytes) toast('Baixando do Drive… ' + Math.min(100, Math.round(p.bytes * 100 / p.totalBytes)) + '%'); }
async function offloadNow(silent) {
  try {
    var r = await N.call('drive.offload'); await refreshHave(); redrawGalleryNow();
    var msg = r.count ? 'Espaço liberado: ' + fmtBytes(r.freed) + ' (' + r.count + ' arquivo(s) agora só no Drive).' : 'Nada novo para liberar.';
    if ($('offloadMsg')) $('offloadMsg').textContent = msg;
    if (!silent || r.count) toast(msg);
    return r;
  } catch (e) { if (!silent) infoBox('Não foi possível liberar espaço', e.message || 'Tente novamente.'); }
}
function openMedia(id, ctx, replace) {
  if (localSet && !localSet[id]) { fetchFromDrive(id).then(function (ok) { if (ok) openMediaNow(id, ctx, replace); }); return; }
  openMediaNow(id, ctx, replace);
}
function openMediaNow(id, ctx, replace) {
  var it = itemById(id); if (!it) return;
  curId = id;
  if (ctx) ctxIds = ctx;
  var target = it.type === 'image' ? 'photoViewer' : 'videoPlayer';
  if (replace || topScreen() === 'photoViewer' || topScreen() === 'videoPlayer') { leave(topScreen()); replaceTop(target); } else go(target);
}
function drawPhoto() {
  var it = itemById(curId); if (!it) return;
  var box = $('photoContent'); box.classList.remove('expanded'); box.innerHTML = '<img src="' + mediaUrl(it.id) + '" alt="' + esc(it.name) + '" draggable="false">';
  var i = ctxIds.indexOf(curId); $('photoTitle').textContent = ctxIds.length > 1 ? 'Foto ' + (i + 1) + ' de ' + ctxIds.length : 'Visualizar foto';
  $('photoFavTxt').textContent = it.fav ? 'Desfavoritar' : 'Favoritar';
  zoom = 1; tx = 0; ty = 0;
  drawDots();
}
function drawDots() {
  var host = $('photoViewer'), el = $('pgDots'); if (!host) return;
  if (!el) { el = document.createElement('div'); el.id = 'pgDots'; el.className = 'pgdots'; host.appendChild(el); }
  var n = ctxIds.length, i = ctxIds.indexOf(curId);
  if (n < 2 || i < 0) { el.innerHTML = ''; return; }
  var c = Math.min(5, n), pos = n <= 5 ? i : (i < 2 ? i : i >= n - 2 ? 5 - (n - i) : 2), h = '';
  for (var k = 0; k < c; k++) h += '<i' + (k === pos ? ' class="on"' : '') + '></i>';
  el.innerHTML = h;
}
ENTER.photoViewer = function () { drawPhoto(); };
var vid = null, plSpeed = 1, plLoop = false, plDrag = false, plHide = 0, plSeeking = false, plWas = false, plSeekTimer = 0;
var PL_PLAY = '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M8 5.2v13.6a1 1 0 0 0 1.5.9l11-6.8a1 1 0 0 0 0-1.8l-11-6.8A1 1 0 0 0 8 5.2z"/></svg>';
var PL_PAUSE = '<svg viewBox="0 0 24 24" fill="currentColor"><rect x="6" y="5" width="4.4" height="14" rx="1.3"/><rect x="13.6" y="5" width="4.4" height="14" rx="1.3"/></svg>';
var PL_NOTE = '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M20 3.2 9 5.4v10.1a3.6 3.6 0 1 0 1.8 3.1V9.4l7.4-1.5v5.6a3.6 3.6 0 1 0 1.8 3.1z"/></svg>';
function playlist() { return ctxIds.filter(function (id) { var i = itemById(id); return i && !i.trashed && i.type !== 'image'; }); }
function neighbor(d) { var l = playlist(), i = l.indexOf(curId); return i < 0 ? null : l[i + d] || null; }
function plPaint(t) {
  var d = vid && isFinite(vid.duration) ? vid.duration : 0; if (t === undefined) t = vid ? vid.currentTime : 0;
  var p = d ? t / d : 0, sk = $('vidSeek');
  if (!plDrag) sk.value = Math.round(p * 1000);
  sk.style.setProperty('--p', (p * 100) + '%'); $('vidCur').textContent = fmtTime(t); $('vidDur').textContent = fmtTime(d);
}
function plPlayIcon() { var on = !!(vid && !vid.paused); $('vidPlay').innerHTML = on ? PL_PAUSE : PL_PLAY; var w = qs('.pl-audio'); if (w) w.classList.toggle('playing', on); }
function plSeekTo(t) {
  if (!vid) return; var el = vid, d = isFinite(el.duration) ? el.duration : 0;
  t = Math.max(0, d ? Math.min(t, Math.max(0, d - 0.05)) : t);
  var was = plWas || !el.paused; plWas = false; plSeeking = true; plDrag = false;
  try { el.currentTime = t; } catch (e) { }
  plPaint(t); clearTimeout(plSeekTimer);
  var done = function () { if (vid !== el) return; plSeeking = false; plPaint(); if (was && el.paused && !el.ended) el.play().catch(function () { }); plPlayIcon(); };
  var once = function () { el.removeEventListener('seeked', once); clearTimeout(plSeekTimer); done(); };
  el.addEventListener('seeked', once);
  plSeekTimer = setTimeout(function () { el.removeEventListener('seeked', once); done(); }, 4000);
}
function plToggle() { if (!vid) return; if (vid.paused) vid.play().catch(function () { }); else vid.pause(); }
function plControls(show) {
  var p = $('videoPlayer'); clearTimeout(plHide); p.classList.toggle('clean', !show);
  if (show && p.classList.contains('fullscreen-video')) plHide = setTimeout(function () { if (vid && !vid.paused && !plDrag) p.classList.add('clean'); }, 3500);
}
function plFull(on) { $('videoPlayer').classList.toggle('fullscreen-video', on); plControls(true); N.call('app.landscape', { on: on }).catch(function () { }); }
ENTER.videoPlayer = function () {
  var it = itemById(curId); if (!it) return;
  var aud = it.type === 'audio', src = mediaUrl(it.id);
  $('videoContent').innerHTML = aud ? '<div class="pl-audio"><div class="pl-art">' + PL_NOTE + '</div><div class="pl-wave">' + new Array(16).join('<i></i>') + '</div><div class="pl-name">' + esc(it.name) + '</div><div class="pl-info">' + esc(extOf(it.name).toUpperCase()) + ' · ' + fmtBytes(it.size) + '</div><audio id="vid" preload="metadata" src="' + src + '"></audio></div>' : '<video id="vid" playsinline preload="metadata" src="' + src + '"></video>';
  var el = vid = $('vid'); $('videoTitle').textContent = aud ? 'Tocando áudio' : it.name;
  el.playbackRate = el.defaultPlaybackRate = plSpeed; el.loop = plLoop;
  var mine = function (fn) { return function () { if (vid === el) fn(); }; };
  ['timeupdate', 'loadedmetadata', 'durationchange', 'seeked'].forEach(function (n) { el.addEventListener(n, mine(function () { if (!plDrag && !plSeeking) plPaint(); })); });
  el.addEventListener('play', mine(plPlayIcon)); el.addEventListener('pause', mine(function () { plPlayIcon(); plControls(true); }));
  el.addEventListener('playing', mine(function () { plControls(true); }));
  el.addEventListener('ended', mine(function () { var n = aud && neighbor(1); if (n) openMedia(n, null, true); }));
  el.addEventListener('error', mine(function () { toast(aud ? 'Este formato de áudio não toca no app.' : 'Não foi possível reproduzir este vídeo.'); }));
  if (!aud) el.addEventListener('click', function () { var p = $('videoPlayer'); if (p.classList.contains('fullscreen-video')) plControls(p.classList.contains('clean')); else plToggle(); });
  $('vidFull').style.display = aud ? 'none' : ''; $('vidPrev').disabled = !neighbor(-1); $('vidNext').disabled = !neighbor(1);
  $('vidSpeed').textContent = String(plSpeed).replace('.', ',') + 'x'; $('vidLoop').classList.toggle('on', plLoop);
  plDrag = false; plSeeking = false; plWas = false; plPaint(0); plPlayIcon();
  el.play().catch(function () { });
};
function stopVideo() {
  var v = $('vid'); vid = null; plSeeking = false; plDrag = false; clearTimeout(plSeekTimer); if (v) { try { v.pause(); v.removeAttribute('src'); v.load(); } catch (e) { } }
  clearTimeout(plHide); var p = $('videoPlayer'); if (p) p.classList.remove('fullscreen-video', 'clean'); N.call('app.landscape', { on: false }).catch(function () { });
}
var zoom = 1, tx = 0, ty = 0;
function applyZoom() { var im = qs('#photoContent img'); if (im) im.style.transform = 'translate(' + tx + 'px,' + ty + 'px) scale(' + zoom + ')'; }
function drawMediaDetails() {
  var it = itemById(curId); if (!it) { back(); return; }
  var al = albumById(it.album);
  $('mdNameV').textContent = it.name; $('mdDate').textContent = fmtDate(dkey(new Date(it.added))) + ' ' + pad(new Date(it.added).getHours()) + ':' + pad(new Date(it.added).getMinutes());
  $('mdAlbumV').textContent = al ? al.name : 'Sem álbum'; $('mdSize').textContent = fmtBytes(it.size) + (it.w ? ' · ' + it.w + '×' + it.h : '');
  $('mdType').textContent = it.type === 'video' ? 'Vídeo' : it.type === 'audio' ? 'Áudio' : 'Foto';
  $('mdDrive').textContent = '…';
  (async function () {
    try {
      var r = await N.call('drive.where', { id: it.id });
      if (!r.email) { await refreshDrive(); if (drive && drive.connected) { await N.call('drive.scan'); r = await N.call('drive.where', { id: it.id }); } }
      if (curId === it.id) $('mdDrive').textContent = r.email || 'Não identificada';
    } catch (e) { if (curId === it.id) $('mdDrive').textContent = 'Não identificada'; }
  })();
}

/* ---------- importação ---------- */
var imp = { cancel: false, total: 0, done: 0, bytes: 0, totalBytes: 0, cur: 0 };
async function startImport() {
  var picks; try { picks = await N.call('pick.media'); } catch (e) { toast('Não foi possível abrir o seletor.'); return; }
  if (!picks || !picks.length) return;
  await importList(picks, stack.indexOf('albumDetail') >= 0 ? curAlbum : '');
}
async function importList(picks, albumId, quiet) {
  imp = { cancel: false, total: picks.length, done: 0, bytes: 0, totalBytes: picks.reduce(function (s, p) { return s + (p.size || 0); }, 0), cur: 0 };
  imFiles = picks.map(function (p) { return { name: p.name, s: 'wait' }; }); imRender();
  if (!quiet) { go('importProgress'); $('btnImDone').style.display = 'none'; $('btnImCancel').style.display = ''; $('imHint').textContent = ''; }
  var added = [], kept = 0, deleted = 0, failed = 0;
  N.call('app.keep', { on: true }).catch(function () { });
  for (var i = 0; i < picks.length && !imp.cancel; i++) {
    var p = picks[i]; imp.cur = 0; if (imFiles[i]) { imFiles[i].s = 'send'; imRender(); }
    if (!quiet) { $('imFile').textContent = p.name; updImp(); }
    try {
      var r = await N.call('vault.import', { uri: p.uri, name: p.name, size: p.size, mime: p.mime, del: !!app.settings.deleteOriginal, idx: i });
      var it = { id: r.id, name: r.name || p.name, type: r.type, mime: r.mime || p.mime, size: r.size, w: r.w || 0, h: r.h || 0, added: Date.now() + i, album: albumId, fav: false, trashed: 0 };
      meta.items.push(it); added.push(it); if (localSet) localSet[r.id] = true; imp.done++; if (imFiles[i]) imFiles[i].s = 'ok'; await saveMetaNow(); imp.bytes += (p.size || r.size); if (r.deleted) deleted++; else kept++;
    } catch (e) { if (e.code === 'CANCELED') { imp.cancel = true; } else { failed++; if (imFiles[i]) { imFiles[i].s = 'err'; imFiles[i].msg = e.message || 'Erro'; } } }
    imRender();
    if (!quiet) updImp();
  }
  saveMeta(); N.call('app.keep', { on: false }).catch(function () { });
  if (added.length) setTimeout(maybeAutoBackup, 1200);
  var res = { added: added.length, kept: kept, deleted: deleted, failed: failed, canceled: imp.cancel };
  if (quiet) return res;
  $('btnImCancel').style.display = 'none'; $('btnImDone').style.display = '';
  $('imHint').textContent = 'Importação concluída: ' + added.length + ' arquivo(s) adicionado(s).' + (failed ? ' ' + failed + ' falharam.' : '') + (app.settings.deleteOriginal ? (deleted ? ' ' + deleted + ' original(is) removido(s) do telefone.' : ' Os originais foram mantidos.') : '');
  $('imBar').style.width = '100%';
  toast('Arquivos adicionados');
  return res;
}
var imFiles = [];
function imRender() {
  var el = $('imList'); if (!el) return;
  var C = { wait: '41', send: '40', ok: '41', err: '39' }, DOT = { wait: '38', send: '40', ok: '41', err: '39' };
  el.innerHTML = imFiles.map(function (f) { return '<div class="imrow ' + f.s + '"><img src="assets/dawn/comp/componente_' + DOT[f.s] + '.png" alt=""><span>' + esc(f.name) + '</span><small>' + (f.s === 'ok' ? 'Enviado' : f.s === 'err' ? esc(f.msg || 'Erro') : f.s === 'send' ? 'Enviando…' : 'Aguardando') + '</small></div>'; }).join('');
  var cur = el.querySelector('.send'); if (cur && cur.scrollIntoView) cur.scrollIntoView({ block: 'nearest' });
}
function updImp() {
  var b = imp.bytes + imp.cur;
  $('imBar').style.width = (imp.totalBytes ? Math.min(100, Math.round(b * 100 / imp.totalBytes)) : Math.round(imp.done * 100 / imp.total)) + '%';
  $('imText').textContent = (Math.min(imp.total, imp.done + 1)) + ' de ' + imp.total + ' arquivos · ' + fmtBytes(b) + ' de ' + fmtBytes(imp.totalBytes);
}
evHandlers.prog = function (p) {
  xferFromProg(p);
  if (p.kind === 'imp') { imp.cur = p.bytes || 0; if (topScreen() === 'importProgress') updImp(); if (mode === 'share') shareProg(p); }
  else if (p.kind === 'bk') bkProg(p);
  else if (p.kind === 'dl') dlProg(p);
  else if (p.kind === 'rs') rsProg(p);
};

/* ---------- modo "receber do Compartilhar" ---------- */
var shareState = { names: [] };
function shareProg(p) {
  var set = function (id, cls) { var e = $(id); if (e) e.className = cls || ''; };
  if (p.phase === 'copy') { set('stepCopy', 'step-active'); set('stepVerify', ''); set('stepDelete', ''); }
  else if (p.phase === 'verify') { set('stepCopy', 'step-done'); set('stepVerify', 'step-active'); set('stepDelete', ''); }
  else if (p.phase === 'delete') { set('stepCopy', 'step-done'); set('stepVerify', 'step-done'); set('stepDelete', 'step-active'); }
  if (p.total) $('shareReceiveProgress').style.width = Math.min(100, Math.round(((shareState.doneBytes || 0) + (p.bytes || 0)) * 100 / p.total)) + '%';
}
async function shareMode() {
  document.body.classList.add('sharemode');
  qa('.screen').forEach(function (x) { x.classList.remove('active'); });
  var sr = $('shareReceive'); sr.classList.add('active');
  $('shareReceiveDone').style.display = 'none'; $('shareReceiveError').style.display = 'none'; $('shareReceiveCard').style.display = '';
  var info; try { info = await N.call('share.info'); } catch (e) { info = { files: [] }; }
  var files = info.files || [];
  if (!files.length || !app.settings.phoneGallery) { $('shareReceiveCard').style.display = 'none'; $('shareReceiveError').style.display = 'block'; qs('#shareReceiveError h2').textContent = 'Não foi possível receber os arquivos.'; addShareBack($('shareReceiveError')); return; }
  $('shareReceiveTitle').textContent = 'Salvando ' + files.length + (files.length === 1 ? ' arquivo...' : ' arquivos...');
  var card = $('shareReceiveCard'); qa('.receive-file', card).forEach(function (x) { x.remove(); });
  var steps = qs('.receive-steps', card);
  files.forEach(function (f, i) { steps.insertAdjacentHTML('beforebegin', '<div class="receive-file" id="receiveFile0' + (i + 1) + '">' + esc(f.name) + ' <span>' + fmtBytes(f.size || 0) + '</span></div>'); });
  $('shareReceiveProgress').style.width = '0%';
  var total = files.reduce(function (s, f) { return s + (f.size || 0); }, 0); shareState.doneBytes = 0; shareState.total = total;
  evHandlers.prog = function (p) { if (p.kind === 'imp') { p.total = total; shareProg(p); } };
  if (app.settings.deleteOriginal) await ensureAccess('Permitir apagar o original', 'Para remover o arquivo do telefone depois de guardar, libere o acesso a todos os arquivos.', 'Manter original');
  var res = await importList(files, '', true);
  await saveMetaNow(); await saveAppNow();
  $('shareReceiveCard').style.display = 'none';
  if (res.added === files.length && res.failed === 0) {
    var d = $('shareReceiveDone'); qs('h2', d).textContent = app.settings.deleteOriginal ? (res.deleted === res.added ? 'Concluído. Original removido do telefone' : 'Concluído. Não foi possível remover o original do telefone') : 'Concluído. Original mantido no telefone';
    d.style.display = 'block'; addShareBack(d);
  } else {
    var er = $('shareReceiveError'); qs('h2', er).textContent = 'Não foi possível verificar a cópia. O original foi mantido.'; er.style.display = 'block'; addShareBack(er);
  }
}
/* sem "acesso a todos os arquivos" o Android não deixa apagar nem gravar */
async function ensureAccess(title, msg, noLabel) {
  var ok = async function () { try { return !!(await N.call('perm.status')).allFiles; } catch (e) { return true; } };
  if (await ok()) return true;
  return new Promise(function (done) {
    var old = evHandlers.resume, finish = function (v) { evHandlers.resume = old; closeModal(); done(v); };
    modalHtml('<h3>' + esc(title) + '</h3><p>' + esc(msg) + '</p><div class="actions"><button class="secondary" id="mCancel">' + esc(noLabel) + '</button><button class="primary" id="mOk">Permitir</button></div>');
    $('mCancel').onclick = function () { finish(false); };
    $('mOk').onclick = function () { N.call('perm.requestAll').catch(function () { }); };
    evHandlers.resume = async function () { if (await ok()) finish(true); };
  });
}
function addShareBack(box) {
  if (qs('button', box)) { qs('button', box).onclick = function () { N.call('app.finish').catch(function () { }); }; return; }
  box.insertAdjacentHTML('beforeend', '<button class="primary" id="btnShareBack2">Voltar</button>'); $('btnShareBack2').onclick = function () { N.call('app.finish').catch(function () { }); };
}

/* ---------- permissões ---------- */
async function drawPermissions() {
  var s = {}; try { s = await N.call('perm.status'); } catch (e) { }
  function pill(rowId, ok) {
    var p = qs('.status-pill', $(rowId)); if (!p) return; p.textContent = ok ? 'Permitido' : 'Não permitido'; p.className = 'status-pill ' + (ok ? 'allowed' : 'denied');
  }
  pill('rowAllowFiles', !!(s.allFiles || s.media)); pill('rowDeleteFiles', !!s.allFiles); pill('rowShareFiles', !!s.share);
  $('btnAllowFiles').textContent = (s.allFiles || s.media) ? 'Ajustar' : 'Permitir'; $('btnDeleteFiles').textContent = s.allFiles ? 'Ajustar' : 'Permitir'; $('btnShareFiles').textContent = s.share ? 'Desativar' : 'Permitir';
}

/* ---------- backup (Google Drive) ---------- */
var drive = { connected: false, email: null };
async function refreshDrive() { try { drive = await N.call('drive.status'); } catch (e) { drive = { connected: false }; } }
async function drawBackup() {
  await refreshDrive(); await refreshDrive2();
  $('driveStatus').textContent = drive.connected ? 'CONECTADO' : 'NÃO CONECTADO'; $('driveStatus').classList.toggle('off', !drive.connected);
  $('drive2Status').textContent = drive2.connected ? 'CONECTADO' : 'NÃO CONECTADO'; $('drive2Status').classList.toggle('off', !drive2.connected);
  $('drive2AccountTxt').textContent = drive2.connected ? (drive2.email || 'Conta Google conectada') : 'Nenhuma conta adicionada.';
  $('btnDrive2Connect').textContent = drive2.connected ? 'Remover conta secundária' : 'Adicionar conta secundária'; DQ.t = 0; driveQuota(true);
  $('driveAccountTxt').textContent = drive.connected ? (drive.email || 'Conta Google conectada') : 'Nenhuma conta Google conectada.';
  $('btnDriveConnect').textContent = drive.connected ? 'Gerenciar conta' : 'Conectar ao Google Drive';
  $('backupMsg').textContent = 'Último backup: ' + (app.lastBackup ? fmtDate(dkey(new Date(app.lastBackup.t))) + ' ' + pad(new Date(app.lastBackup.t).getHours()) + ':' + pad(new Date(app.lastBackup.t).getMinutes()) : 'nunca') + (app.lastBackupErr ? ' · Última falha: ' + app.lastBackupErr.msg : '');
  if (app.settings.driveOffload === undefined) app.settings.driveOffload = true;
  toggleEl($('tgOffload'), offloadOn());
  toggleEl($('tgAutoBackup'), app.settings.autoBackup); toggleEl($('tgIncVideos'), app.settings.incVideos); toggleEl($('tgIncPhotos'), app.settings.incPhotos);
}
var PRIM_MSG = 'A conta principal precisa continuar conectada: é por ela que o app abre todas as mídias, inclusive as guardadas na conta secundária. A troca automática serve só para guardar arquivos novos quando o espaço da principal acaba.';
function drawAccount() {
  $('acctEmail').textContent = drive.email || '—';
  $('acctUsage').textContent = 'Usado por este backup: ' + (app.lastBackup ? fmtBytes(app.lastBackup.bytes) : '—');
  $('acctLast').textContent = 'Último backup: ' + (app.lastBackup ? fmtDate(dkey(new Date(app.lastBackup.t))) : 'nunca');
}
async function connectDrive() {
  try { toast('Escolha a conta no navegador e volte ao app'); var r = await N.call('drive.signIn'); drive = { connected: true, email: r.email }; toast('Conta conectada'); N.call('drive.scan').catch(function () { }); drawBackup(); }
  catch (e) { infoBox('Não foi possível conectar', e.message || 'Tente novamente.'); }
}
var bk = { running: false, paused: false };
async function runBackup(silent) {
  await saveMetaNow(); await saveAppNow();
  if (!silent) { go('backupProgress'); $('bkFile').textContent = 'Preparando...'; $('bkBar').style.width = '0%'; $('bkText').textContent = ''; $('btnBkPause').textContent = 'Pausar'; }
  bk.running = true; bk.silent = !!silent; bk.paused = false;
  try {
    var r = await N.call('drive.backup', { wifiOnly: !silent ? $('bkWifi').checked : true, incPhotos: app.settings.incPhotos, incVideos: app.settings.incVideos, replace: !!bk.replace });
    bk.running = false; bk.replace = false;
    app.lastBackup = { t: Date.now(), files: r.files, bytes: r.bytes }; app.lastBackupErr = null; app.dirty = false; saveApp();
    if (offloadOn() || bk.forceOffload) { bk.forceOffload = false; await offloadNow(true); }
    if (silent) { toast('Backup automático concluído'); return; }
    $('bdDate').textContent = fmtDate(dkey(new Date())) + ' · ' + pad(new Date().getHours()) + ':' + pad(new Date().getMinutes());
    $('bdInfo').textContent = r.files + ' arquivos · ' + fmtBytes(r.bytes);
    stack = stack.filter(function (x) { return x !== 'backupProgress'; }); go('backupDone');
  } catch (e) {
    bk.running = false; xferHide();
    if (silent) { if (e.code !== 'CANCELED') { app.lastBackupErr = { t: Date.now(), msg: e.message || 'Erro desconhecido.', code: e.code }; saveApp(); if (e.code !== 'NO_WIFI' && e.code !== 'NO_NET') toast('Backup automático falhou: ' + (e.message || 'erro')); } return; }
    if (e.code === 'CANCELED') { stack = stack.filter(function (x) { return x !== 'backupProgress'; }); showScreen(topScreen()); enter(topScreen(), { back: true }); return; }
    if (e.code === 'REMOTE_EXISTS') {
      stack = stack.filter(function (x) { return x !== 'backupProgress'; }); showScreen(topScreen());
      confirmBox('Já existe um backup', 'Há um backup de outra galeria nesta conta. Substituir apaga aquele backup. Para recuperá-lo, use "Localizar backup para recuperar".', 'Substituir', function () { bk.replace = true; runBackup(false); });
      return;
    }
    var msgs = { NO_WIFI: 'Sem Wi-Fi. Conecte-se ao Wi-Fi ou desmarque "Somente no Wi-Fi".', NO_NET: 'Sem conexão com a internet.', QUOTA: 'Espaço insuficiente no Google Drive.', AUTH: 'Conta desconectada. Conecte a conta Google novamente.' };
    await refreshDrive2(); $('btnBeAcct').style.display = (e.code === 'QUOTA' && !drive2.connected) ? '' : 'none';
    $('beMsg').textContent = 'Não foi possível concluir o backup.'; $('beDetail').textContent = (e.code === 'QUOTA' ? e.message : msgs[e.code]) || (e.message || 'Erro desconhecido.');
    stack = stack.filter(function (x) { return x !== 'backupProgress'; }); go('backupError');
  }
}
function bkProg(p) {
  if (bk.silent) return;
  $('bkFile').textContent = 'Arquivo atual: ' + (p.file || '');
  var pct = p.totalBytes ? Math.min(100, Math.round(p.bytes * 100 / p.totalBytes)) : 0; $('bkBar').style.width = pct + '%';
  $('bkText').textContent = p.done + ' de ' + p.total + ' arquivos · ' + fmtBytes(p.bytes) + ' de ' + fmtBytes(p.totalBytes);
}
function startBackupFlow() {
  if (!drive.connected) { infoBox('Conecte uma conta Google', 'Conecte sua conta antes de fazer o backup.'); return; }
  if (!app.hasBackupPass) { go('backupPassword'); return; }
  runBackup(false);
}
async function maybeAutoBackup() {
  if (!app.settings.autoBackup || !app.hasBackupPass || !app.dirty || bk.running) return;
  await refreshDrive();
  if (!drive.connected) return;
  runBackup(true);
}
function strength() { var v = $('backupPass1').value; $('strengthLabel').textContent = 'Força da senha: ' + (v.length < 6 ? 'Fraca' : (v.length < 10 || !/\d/.test(v) || !/[A-Za-z]/.test(v)) ? 'Média' : 'Forte'); }
async function saveBackupPassword() {
  var a = $('backupPass1').value, b = $('backupPass2').value;
  if (a.length < 6) { toast('Use ao menos 6 caracteres.'); return; }
  if (a !== b) { toast('As senhas são diferentes.'); return; }
  if (!$('backupUnderstand').checked) { toast('Marque "Entendi".'); return; }
  try { await N.call('backup.setPassword', { password: a }); app.hasBackupPass = true; saveApp(); toast('Salvo'); stack.pop(); runBackup(false); }
  catch (e) { toast('Erro ao salvar a senha.'); }
}
var restoreInfo = null;
async function findRestore() {
  if (!drive.connected) { infoBox('Conecte uma conta Google', 'Conecte sua conta para localizar os backups.'); return; }
  try { restoreInfo = await N.call('drive.list'); } catch (e) { infoBox('Não foi possível consultar', e.message || 'Tente novamente.'); return; }
  if (!restoreInfo || !restoreInfo.found) { infoBox('Nenhum backup encontrado', 'Não há backup desta galeria na conta conectada.'); return; }
  go('restoreList');
}
function drawRestoreList() {
  var r = restoreInfo; if (!r) { $('restoreOptions').innerHTML = ''; return; }
  $('restoreOptions').innerHTML = '<label class="choice"><input type="radio" name="restore" value="0" checked> ' + esc(fmtDate(dkey(new Date(r.date)))) + ' · ' + fmtBytes(r.bytes) + ' · ' + r.photos + ' fotos · ' + r.videos + ' vídeos</label>';
}
function startRestoreFlow() {
  var go2 = function () { go('restorePassword'); };
  if (liveItems().length) confirmBox('Substituir a galeria atual?', 'Esta galeria já tem arquivos. Restaurar vai substituí-los pelo conteúdo do backup.', 'Substituir', go2); else go2();
}
async function runRestore() {
  var pass = $('restorePass').value;
  if (!pass) { $('restorePassError').textContent = 'Digite a senha.'; return; }
  $('restorePassError').textContent = '';
  go('restoreProgress'); $('rsBar').style.width = '0%'; $('rsText').textContent = '';
  try {
    var r = await N.call('drive.restore', { password: pass });
    await loadAll(); app.hasBackupPass = true; app.lastBackup = { t: Date.now(), files: r.items, bytes: r.bytes }; app.dirty = false; saveApp();
    $('rdInfo').textContent = r.albums + ' álbuns · ' + r.photos + ' fotos · ' + r.videos + ' vídeos'; $('rdSkip').textContent = r.skipped + ' itens ignorados por duplicidade';
    stack = stack.filter(function (x) { return x !== 'restoreProgress' && x !== 'restorePassword'; }); go('restoreDone');
  } catch (e) {
    stack = stack.filter(function (x) { return x !== 'restoreProgress'; }); showScreen('restorePassword'); stack.push('restorePassword'); stack = stack.filter(function (x, i, a) { return a.indexOf(x) === i; });
    if (e.code === 'BAD_PASS') $('restorePassError').textContent = 'Senha incorreta. Tente novamente.';
    else if (e.code === 'CANCELED') { back(); }
    else $('restorePassError').textContent = e.message || 'Erro ao restaurar.';
  }
}
function rsProg(p) {
  $('rsFile').textContent = p.phase === 'files' ? 'Restaurando fotos e vídeos...' : 'Preparando...';
  var pct = p.total ? Math.min(100, Math.round(p.done * 100 / p.total)) : 0; $('rsBar').style.width = pct + '%'; $('rsText').textContent = pct + '% · ' + p.done + ' de ' + p.total + ' itens';
}

/* ---------- ligações dos botões ---------- */
function on(id, ev, fn) { var e = $(id); if (e) e.addEventListener(ev, fn); }
function delegate(rootId, sel, fn) {
  var r = $(rootId); if (!r) return;
  r.addEventListener('click', function (e) { var t = e.target.closest(sel); if (t && r.contains(t)) fn(t, e); });
}
function wire() {
  /* calendário */
  on('btnPreviousMonth', 'click', function () { cur = new Date(cur.getFullYear(), cur.getMonth() - 1, 1); drawCalendar(); });
  on('btnNextMonth', 'click', function () { cur = new Date(cur.getFullYear(), cur.getMonth() + 1, 1); drawCalendar(); });
  on('btnToday', 'click', function () { sel = new Date(); cur = new Date(sel.getFullYear(), sel.getMonth(), 1); drawCalendar(); });
  on('btnMenu', 'click', openDrawer);
  on('drawerClose', 'click', closeDrawer); on('drawerScrim', 'click', closeDrawer);
  on('drawerSettings', 'click', closeDrawer);
  var c1 = $('cal1'), c3 = $('cal3');
  if (c1 && c3) {
    drawerCalOn = c1.querySelector('svg').outerHTML; drawerCalOff = c3.querySelector('svg').outerHTML;
    var holder = document.createElement('div'); holder.id = 'drawerCals'; c1.parentNode.insertBefore(holder, c1);
    ['cal1', 'cal2', 'cal3'].forEach(function (i) { var e = $(i); if (e) e.parentNode.removeChild(e); });
    qa('#drawer .drawer-item.acct').forEach(function (e) { e.style.display = 'none'; });
    var grp = qs('#drawer .drawer-item.group'); if (grp) grp.addEventListener('click', function () { var h = $('drawerCals'); h.style.display = h.style.display === 'none' ? '' : 'none'; });
  }
  delegate('drawer', '.drawer-item[data-cal]', function (t) { var c = calById(t.getAttribute('data-cal')); if (c) { c.on = !c.on; saveApp(); drawDrawerCals(); drawCalendar(); } });
  delegate('drawer', '.drawer-item[data-view]', function (t) {
    var v = t.getAttribute('data-view'); closeDrawer();
    if (v === 'year') go('year'); else if (v === 'agenda') go('agenda');
    else if (v === 'month') { stack = ['calendar']; showScreen('calendar'); drawCalendar(); }
    else { stack = ['calendar']; showScreen('calendar'); drawCalendar(); toast(v === 'week' ? 'Visão semanal em breve' : 'Visão diária em breve'); }
  });
  on('monthTitle', 'click', openPicker);
  on('pickerScrim', 'click', closePicker);
  on('pickerRange', 'click', function () { pickMode = pickMode === 'months' ? 'years' : 'months'; if (pickMode === 'years') pickStart = pickY - 1; drawPicker(); });
  on('pickerPrev', 'click', function () { if (pickMode === 'months') pickY--; else pickStart -= 12; drawPicker(); });
  on('pickerNext', 'click', function () { if (pickMode === 'months') pickY++; else pickStart += 12; drawPicker(); });
  delegate('pickerMonths', '.pk', function (t) {
    var m = +t.getAttribute('data-m'); cur = new Date(pickY, m, 1);
    var td = new Date(); sel = (td.getFullYear() === pickY && td.getMonth() === m) ? td : new Date(cur);
    closePicker(); drawCalendar();
  });
  delegate('pickerYears', '.pk', function (t) { pickY = +t.getAttribute('data-y'); pickMode = 'months'; drawPicker(); });
  on('yearToday', 'click', function () { sel = new Date(); cur = new Date(sel.getFullYear(), sel.getMonth(), 1); stack = ['calendar']; showScreen('calendar'); drawCalendar(); });
  delegate('days', '.day', function (b) {
    var d = parseKey(b.getAttribute('data-k'));
    if (d.getMonth() !== cur.getMonth()) { cur = new Date(d.getFullYear(), d.getMonth(), 1); }
    sel = d; tapN = 0; drawCalendar();
  });
  var tapN = 0, tapT = 0;
  on('dayDetail', 'click', function (e) {
    var ev = e.target.closest('.evline');
    if (ev) { openEvent(ev.getAttribute('data-id'), dkey(sel)); return; }
    if (isGestureDay(sel)) { tapN++; clearTimeout(tapT); tapT = setTimeout(function () { tapN = 0; }, 4000); if (tapN >= (app.gesture.taps || 7)) { tapN = 0; tryOpenGallery(); } } else tapN = 0;
  });
  var dots = 0, dotT = 0;
  on('secretDot', 'click', function () {
    dots++; clearTimeout(dotT); dotT = setTimeout(function () { dots = 0; }, 3000);
    if (dots >= 5) {
      dots = 0;
      if (app.sec.hasPin && !advOK) askPin('Confirmar identidade', 'Digite seu PIN para continuar.', function () { advOK = true; go('advanced'); });
      else go('advanced');
    }
  });
  /* evento */
  on('btnSaveEvent', 'click', saveEvent);
  on('btnEditEvent', 'click', function () { editingId = detailEv; go('eventForm', { keep: true }); });
  on('btnDeleteEvent', 'click', function () {
    confirmBox('Excluir evento?', 'Este evento será removido do calendário.', 'Excluir evento', function () {
      app.events = app.events.filter(function (e) { return e.id !== detailEv; }); saveApp(); scheduleReminders(); stack = ['calendar']; showScreen('calendar'); drawCalendar(); toast('Evento excluído');
    });
  });
  ['agendaList', 'remindersList', 'evSearchResults'].forEach(function (id) { delegate(id, '.evline', function (t) { openEvent(t.getAttribute('data-id'), t.getAttribute('data-d')); }); });
  on('btnAddReminder', 'click', function () { go('eventForm'); });
  on('evSearchInput', 'input', runEventSearch);
  delegate('yearGrid', '.ymonth', function (t) { var m = +t.getAttribute('data-m'); cur = new Date(cur.getFullYear(), m, 1); sel = new Date(cur); stack = ['calendar']; showScreen('calendar'); drawCalendar(); });
  /* calendários */
  delegate('calList', '.row', function (t) {
    if (t.id === 'btnNewCal') { $('calendarName').value = ''; go('addCalendar'); return; }
    var c = calById(t.getAttribute('data-cal')); if (c) { c.on = !c.on; saveApp(); drawCalendars(); }
  });
  on('btnAddCalendar', 'click', function () { var n = $('calendarName').value.trim(); if (!n) { toast('Informe o nome do calendário.'); return; } app.calendars.push({ id: uid('c'), name: n, color: $('calendarColor').value, on: true }); saveApp(); toast('Calendário adicionado'); back(); });
  /* configurações convencionais */
  delegate('weekOpts', '.row', function (t) { app.settings.weekStart = +t.getAttribute('data-v'); saveApp(); setChoiceIcons($('weekOpts'), app.settings.weekStart); });
  bindToggle('rowAlerts', 'tgAlerts', 'alerts', async function (nv) { if (nv) { try { await N.call('perm.notif'); } catch (e) { } } setTimeout(scheduleReminders, 50); });
  bindToggle('rowSound', 'tgSound', 'sound', function () { setTimeout(scheduleReminders, 50); });
  bindToggle('rowVibrate', 'tgVibrate', 'vibrate', function () { setTimeout(scheduleReminders, 50); });
  on('rowDark', 'click', function () { toast('Só o tema escuro está disponível.'); toggleEl($('tgDark'), true); });
  on('rowEventColor', 'click', function () { go('eventColor'); });
  delegate('swatches', 'button', function (t) { tmpColor = t.getAttribute('data-c'); qa('#swatches button').forEach(function (b) { b.style.outline = b === t ? '3px solid white' : 'none'; }); });
  on('btnSaveColor', 'click', function () { app.settings.eventColor = tmpColor || app.settings.eventColor; document.documentElement.style.setProperty('--blue', app.settings.eventColor); saveApp(); toast('Salvo'); back(); });
  on('rowLang', 'click', function () { go('languageOptions'); });
  on('rowDateFmt', 'click', function () { go('dateFormatOptions'); });
  [['languageOptions', function () { app.settings.lang = tmpVal; }], ['dateFormatOptions', function () { app.settings.dateFmt = tmpVal; }], ['sortOptions', function () { app.settings.sortBy = tmpVal; }], ['viewOptions', function () { app.settings.view = tmpVal; }]].forEach(function (pair) {
    var id = pair[0], sec = $(id);
    delegate(id, '.choice', function (t) { tmpVal = t.getAttribute('data-v'); setChoiceIcons(sec, tmpVal); });
    var save = qs('.primary', sec); if (save) save.addEventListener('click', function () { if (tmpVal == null) { back(); return; } pair[1](); saveApp(); toast('Salvo'); back(); });
  });
  /* avançadas */
  on('rowStorageAdvanced', 'click', function () { go('storageSettings'); });
  on('rowPermissionsAdvanced', 'click', function () { go('permissions'); });
  on('rowSharePrefsAdvanced', 'click', function () { go('sharePrefs'); });
  on('rowStorageMenu', 'click', function () { go('storageSettings'); });
  on('rowStorageGallerySettings', 'click', function () { go('storageSettings'); });
  on('btnSaveAccess', 'click', saveAccess);
  on('rowDynIcon', 'click', function () { app.settings.dynIcon = app.settings.dynIcon === false; toggleEl($('tgDynIcon'), app.settings.dynIcon); saveApp(); N.call('icon.update', { dyn: app.settings.dynIcon }).catch(function () { }); });
  on('btnSaveSecurity', 'click', function () {
    var v = $('pinField').value;
    if (!v) { go('pinCreate'); return; }
    if (!/^\d{4,8}$/.test(v)) { toast('Use de 4 a 8 dígitos.'); return; }
    var run = async function () { await savePinFlow(v); $('pinField').value = ''; toast('PIN salvo'); };
    if (app.sec.hasPin) askPin('Confirmar PIN atual', 'Digite o PIN atual para trocar.', run); else run();
  });
  on('rowBio', 'click', async function () {
    var nv = !app.settings.bio;
    if (nv) { try { var r = await N.call('bio.prompt'); if (!r.ok) return; } catch (e) { toast('Biometria não disponível neste aparelho.'); return; } }
    app.settings.bio = nv; toggleEl($('tgBio'), nv); saveApp();
  });
  bindToggle('rowLockExit', 'tgLockExit', 'lockOnExit');
  bindToggle('rowLockExit2', 'tgLockExit2', 'lockOnExit', function (nv) { toggleEl($('tgLockExit'), nv); });
  /* PIN */
  on('keypad', 'click', function (e) { var b = e.target.closest('button'); if (b) pinDigit(b.getAttribute('data-k')); });
  on('newPin', 'focus', function () { pinTarget = 'newPin'; }); on('confirmPin', 'focus', function () { pinTarget = 'confirmPin'; });
  on('btnSavePin', 'click', function () { pinVerified = false; saveNewPin(); });
  on('btnUnlock', 'click', async function () {
    var r = await verifyPin($('lockPin').value); $('lockPin').value = '';
    if (r.ok) openGallery(); else if (r.locked) go('lockedOut'); else $('lockMsg').textContent = 'PIN incorreto · restam ' + r.left + ' tentativas';
  });
  on('btnLockBio', 'click', async function () { if (!app.settings.bio) { toast('Ative a biometria nas configurações.'); return; } try { var b = await N.call('bio.prompt'); if (b.ok) openGallery(); } catch (e) { toast('Biometria não disponível.'); } });
  on('btnLockedBack', 'click', function () { if (lockLeft() > 0) { stack = ['calendar']; showScreen('calendar'); } else back(); });
  /* galeria – preferências */
  bindToggle('rowVideosFirst', 'tgVideosFirst', 'videosFirst');
  bindToggle('rowConfirmDel', 'tgConfirmDel', 'confirmDelete');
  bindToggle('rowShots', 'tgShots', 'blockShots', function (nv) { syncSecure(); });
  on('rowSort', 'click', function () { go('sortOptions'); }); on('rowView', 'click', function () { go('viewOptions'); });
  on('btnClearCache', 'click', function () { confirmBox('Limpar cache?', 'Somente arquivos temporários serão removidos.', 'Limpar cache', async function () { try { await N.call('cache.clear'); } catch (e) { } toast('Cache limpo'); drawStorage(); }); });
  /* galeria */
  delegate('albums', '.album', function (t) { curAlbum = t.getAttribute('data-album'); go('albumDetail'); });
  ['recent', 'allGrid', 'favGrid', 'albumGrid', 'searchGrid'].forEach(function (id) {
    delegate(id, '[data-id]', function (t) {
      var ids = id === 'recent' ? looseList().map(function (i) { return i.id; }) : ctxIds;
      openMedia(t.getAttribute('data-id'), ids);
    });
  });
  delegate('trashGrid', '[data-id]', function (t) {
    trashSelId = t.getAttribute('data-id'); var it = itemById(trashSelId); if (!it) return;
    modalHtml('<h3>' + esc(it.name) + '</h3><button class="row" id="mRest">Restaurar</button><button class="row danger" id="mDelF">Excluir definitivamente</button><button class="secondary full" id="mCancel">Cancelar</button>');
    $('mCancel').onclick = closeModal;
    $('mRest').onclick = function () { it.trashed = 0; if (!albumById(it.album)) it.album = ''; saveMeta(); closeModal(); drawTrash(); toast('Restaurado'); };
    $('mDelF').onclick = function () { closeModal(); confirmBox('Excluir definitivamente?', 'Esta mídia não poderá ser recuperada.', 'Excluir', async function () { await deleteForever([it.id]); drawTrash(); }); };
  });
  on('btnEmptyTrash', 'click', function () {
    var ids = meta.items.filter(function (i) { return i.trashed; }).map(function (i) { return i.id; });
    if (!ids.length) { toast('A lixeira está vazia.'); return; }
    confirmBox('Esvaziar lixeira?', 'Os arquivos serão excluídos definitivamente.', 'Esvaziar', async function () { await deleteForever(ids); drawTrash(); toast('Lixeira esvaziada'); });
  });
  on('gallerySearchInput', 'input', runGallerySearch);
  on('filePicker', 'click', function (e) { e.preventDefault(); startImport(); });
  on('btnImportDone', 'click', function () { stack = ['calendar', 'gallery']; showScreen('gallery'); enter('gallery', {}); });
  on('btnImCancel', 'click', function () { confirmBox('Cancelar importação?', 'Os arquivos já importados permanecem na galeria.', 'Cancelar importação', function () { imp.cancel = true; N.call('vault.cancel').catch(function () { }); }); });
  on('btnImDone', 'click', function () { stack = ['calendar', 'gallery']; if (curAlbum && topScreen() !== 'gallery') { } showScreen('gallery'); enter('gallery', {}); });
  on('btnMore', 'click', function () { homeLimit += PAGE * 2; drawGallery(); });
  on('btnLooseSelect', 'click', function () { go('selectItems'); });
  /* seleção */
  delegate('selectGrid', '[data-id]', function (t) { var id = t.getAttribute('data-id'); if (selected[id]) delete selected[id]; else selected[id] = true; drawSelect(); });
  on('btnSelAll', 'click', function () { var sc = selectScope(), all = sc.length && sc.every(function (i) { return selected[i.id]; }); if (all) selected = {}; else sc.forEach(function (i) { selected[i.id] = true; }); drawSelect(); });
  on('btnSelMenu', 'click', function () {
    modalHtml('<h3>Opções da seleção</h3><div class="actions" style="flex-direction:column;gap:10px"><button class="secondary" id="oAll">Selecionar todos</button><button class="secondary" id="oNone">Desmarcar todos</button><button class="secondary" id="oFav">Favoritar selecionados</button><button class="secondary" id="oDet">Detalhes da mídia</button><button class="secondary" id="oClose">Fechar</button></div>');
    $('oAll').onclick = function () { closeModal(); selectScope().forEach(function (i) { selected[i.id] = true; }); drawSelect(); };
    $('oNone').onclick = function () { closeModal(); selected = {}; drawSelect(); };
    $('oFav').onclick = function () { closeModal(); var ids = Object.keys(selected); if (!ids.length) { toast('Selecione ao menos um item.'); return; } ids.forEach(function (id) { var i = itemById(id); if (i) i.fav = true; }); saveMeta(); toast('Itens adicionados aos favoritos'); };
    $('oDet').onclick = function () { closeModal(); var ids = Object.keys(selected); if (ids.length !== 1) { toast('Selecione um único item.'); return; } curId = ids[0]; go('mediaDetails'); };
    $('oClose').onclick = closeModal;
  });
  on('btnSelDet', 'click', function () { var ids = Object.keys(selected); if (ids.length !== 1) { toast('Selecione um único item.'); return; } curId = ids[0]; go('mediaDetails'); });
  on('btnSelShare', 'click', function () { shareItems(Object.keys(selected)); });
  on('btnSelMove', 'click', function () { var ids = Object.keys(selected); if (!ids.length) { toast('Selecione ao menos um item.'); return; } pickAlbumModal('Mover para álbum', function (v) { ids.forEach(function (id) { var i = itemById(id); if (i) i.album = v; }); saveMeta(); selected = {}; drawSelect(); toast('Salvo'); }); });
  on('btnSelSave', 'click', function () { var ids = Object.keys(selected); if (!ids.length) { toast('Selecione ao menos um item.'); return; } exportItems(ids); });
  on('btnSelDelete', 'click', function () { var ids = Object.keys(selected); if (!ids.length) { toast('Selecione ao menos um item.'); return; } trashItems(ids, false); });
  /* visualizador */
  on('btnPhotoFav', 'click', function () { toggleFav(curId); });
  on('btnPhotoMore', 'click', function () { modal('mediaOptions'); });
  on('btnMdTrash', 'click', function () { trashItems([curId], false); setTimeout(function () { if (topScreen() === 'mediaDetails') { stack = ['calendar', 'gallery']; showScreen('gallery'); enter('gallery', {}); } }, 0); });
  on('mdName', 'click', function () {
    var it = itemById(curId); if (!it) return;
    modalHtml('<h3>Editar nome</h3><input class="field" id="mediaNewName" value="' + esc(it.name) + '"><div class="actions"><button class="secondary" id="mCancel">Cancelar</button><button class="primary" id="mOk">Salvar</button></div>');
    $('mCancel').onclick = closeModal; $('mOk').onclick = function () { var n = $('mediaNewName').value.trim(); if (n) { it.name = n; saveMeta(); } closeModal(); drawMediaDetails(); };
  });
  on('mdAlbum', 'click', function () { pickAlbumModal('Álbum', function (v) { var it = itemById(curId); if (it) { it.album = v; saveMeta(); drawMediaDetails(); } }); });
  on('vidPlay', 'click', function () { plToggle(); plControls(true); });
  on('vidBack', 'click', function () { if (vid) { plSeekTo(vid.currentTime - 10); plControls(true); } });
  on('vidFwd', 'click', function () { if (vid) { plSeekTo(vid.currentTime + 10); plControls(true); } });
  on('vidPrev', 'click', function () { var n = neighbor(-1); if (n) openMedia(n, null, true); });
  on('vidNext', 'click', function () { var n = neighbor(1); if (n) openMedia(n, null, true); });
  on('vidSeek', 'input', function () { if (vid && vid.duration) { if (!plDrag) plWas = !vid.paused; plDrag = true; clearTimeout(plHide); plPaint(vid.duration * this.value / 1000); } });
  var seekGo = function () { var k = $('vidSeek'); if (vid && vid.duration && plDrag) plSeekTo(vid.duration * k.value / 1000); plDrag = false; plControls(true); };
  on('vidSeek', 'change', seekGo); on('vidSeek', 'pointerup', seekGo); on('vidSeek', 'touchend', seekGo); on('vidSeek', 'pointercancel', seekGo);
  on('vidSpeed', 'click', function () { var l = [1, 1.25, 1.5, 2, 0.75]; plSpeed = l[(l.indexOf(plSpeed) + 1) % l.length]; if (vid) vid.playbackRate = vid.defaultPlaybackRate = plSpeed; this.textContent = String(plSpeed).replace('.', ',') + 'x'; plControls(true); });
  on('vidLoop', 'click', function () { plLoop = !plLoop; if (vid) vid.loop = plLoop; this.classList.toggle('on', plLoop); plControls(true); });
  on('vidFull', 'click', function () { plFull(!$('videoPlayer').classList.contains('fullscreen-video')); });
  /* gestos do visualizador de foto */
  var pc = $('photoContent'), sx = 0, sy = 0, st = 0, lastTap = 0, pinch = 0, pz = 1;
  pc.addEventListener('touchstart', function (e) {
    if (e.touches.length === 2) { pinch = Math.hypot(e.touches[0].clientX - e.touches[1].clientX, e.touches[0].clientY - e.touches[1].clientY); pz = zoom; }
    else { sx = e.touches[0].clientX; sy = e.touches[0].clientY; st = Date.now(); }
  }, { passive: true });
  pc.addEventListener('touchmove', function (e) {
    if (e.touches.length === 2 && pinch) { var d = Math.hypot(e.touches[0].clientX - e.touches[1].clientX, e.touches[0].clientY - e.touches[1].clientY); zoom = Math.min(5, Math.max(1, pz * d / pinch)); applyZoom(); }
    else if (zoom > 1 && e.touches.length === 1) { tx += e.touches[0].clientX - sx; ty += e.touches[0].clientY - sy; sx = e.touches[0].clientX; sy = e.touches[0].clientY; applyZoom(); }
  }, { passive: true });
  pc.addEventListener('touchend', function (e) {
    if (pinch) { pinch = 0; if (zoom < 1.05) { zoom = 1; tx = 0; ty = 0; applyZoom(); } return; }
    var c = e.changedTouches[0], dx = c.clientX - sx, dy = c.clientY - sy, dt = Date.now() - st;
    if (zoom === 1 && Math.abs(dx) > 60 && Math.abs(dx) > Math.abs(dy) * 1.5 && dt < 600) {
      var i = ctxIds.indexOf(curId), n = ctxIds[i + (dx < 0 ? 1 : -1)]; if (n) openMedia(n, null, true); return;
    }
    if (Math.abs(dx) < 10 && Math.abs(dy) < 10) {
      var now = Date.now();
      if (now - lastTap < 300) { zoom = zoom > 1 ? 1 : 2.5; tx = 0; ty = 0; applyZoom(); lastTap = 0; }
      else { lastTap = now; setTimeout(function () { if (lastTap && Date.now() - lastTap >= 290 && zoom === 1) { pc.classList.toggle('expanded'); lastTap = 0; } }, 300); }
    }
  });
  pc.addEventListener('click', function (e) { if (e.pointerType === 'mouse') pc.classList.toggle('expanded'); });
  /* permissões e envio pela galeria do telefone */
  on('btnBackPermissions', 'click', function () { if (app.firstRun) { finishFirstRun(); } else back(); });
  on('btnContinuePermissions', 'click', function () { if (app.firstRun) finishFirstRun(); else back(); });
  on('btnAllowFiles', 'click', function () { N.call('perm.requestAll').catch(function () { }); });
  on('btnDeleteFiles', 'click', function () { N.call('perm.requestAll').catch(function () { }); });
  on('btnShareFiles', 'click', async function () { app.settings.phoneGallery = !app.settings.phoneGallery; await N.call('share.setEnabled', { on: app.settings.phoneGallery }).catch(function () { }); saveApp(); drawPermissions(); });
  on('btnAndroidSettings', 'click', function () { N.call('perm.openSettings').catch(function () { }); });
  on('btnBackSharePrefs', 'click', function () { back(); });
  on('rowAllowPhoneGallery', 'click', async function () { app.settings.phoneGallery = !app.settings.phoneGallery; toggleEl($('togglePhoneGallery'), app.settings.phoneGallery); await N.call('share.setEnabled', { on: app.settings.phoneGallery }).catch(function () { }); saveApp(); });
  on('rowDeletePhoneOriginal', 'click', async function () {
    var nv = !app.settings.deleteOriginal;
    if (nv) { var s = {}; try { s = await N.call('perm.status'); } catch (e) { } if (!s.allFiles) { toast('Permita o acesso a todos os arquivos para apagar originais.'); N.call('perm.requestAll').catch(function () { }); return; } }
    app.settings.deleteOriginal = nv; toggleEl($('toggleDeleteOriginal'), nv); saveApp();
  });
  on('btnReceiveBack', 'click', function () { N.call('app.finish').catch(function () { }); });
  /* backup */
  on('btnDrive2Connect', 'click', function () { if (drive2.connected) { confirmBox('Remover conta secundária?', 'Os arquivos que estão nela continuam no Drive dessa conta, mas o app não consegue abri-los até você conectá-la de novo.', 'Remover', async function () { try { await N.call('drive.signOut', { slot: 2 }); } catch (e) { } DQ.t = 0; drawBackup(); }); } else addSecondary(); });
  on('btnBeAcct', 'click', function () { addSecondary(); });
  on('btnDriveConnect', 'click', function () { if (drive.connected) go('driveAccount'); else connectDrive(); });
  on('btnBackupNow', 'click', startBackupFlow);
  on('btnRestoreFind', 'click', findRestore);
  bindToggle('rowWifiAuto', 'tgAutoBackup', 'autoBackup'); bindToggle('rowIncVideos', 'tgIncVideos', 'incVideos'); bindToggle('rowIncPhotos', 'tgIncPhotos', 'incPhotos'); bindToggle('rowOffload', 'tgOffload', 'driveOffload');
  on('btnOffloadNow', 'click', function () { if (!drive.connected) { infoBox('Conecte uma conta Google', 'Conecte sua conta antes de liberar espaço.'); return; } bk.forceOffload = true; startBackupFlow(); });
  on('btnSaveBkPass', 'click', saveBackupPassword); on('backupPass1', 'input', strength);
  on('btnBkPause', 'click', function () { bk.paused = !bk.paused; N.call('drive.pause', { on: bk.paused }).catch(function () { }); $('btnBkPause').textContent = bk.paused ? 'Continuar' : 'Pausar'; });
  on('btnBkCancel', 'click', function () { confirmBox('Cancelar backup?', 'Os arquivos já enviados permanecem no Drive.', 'Cancelar backup', function () { N.call('drive.cancel').catch(function () { }); }); });
  on('btnBdOk', 'click', function () { stack = stack.filter(function (x) { return x !== 'backupDone'; }); showScreen(topScreen()); enter(topScreen(), { back: true }); });
  on('btnBeRetry', 'click', function () { stack = stack.filter(function (x) { return x !== 'backupError'; }); startBackupFlow(); });
  on('btnDisconnect', 'click', function () { if (drive2.connected) { infoBox('Conta principal em uso', PRIM_MSG); return; } confirmBox('Desconectar conta Google?', 'Os backups existentes não serão apagados.', 'Desconectar', async function () { try { await N.call('drive.signOut'); } catch (e) { } drive = { connected: false }; toast('Conta desconectada'); stack = stack.filter(function (x) { return x !== 'driveAccount'; }); showScreen(topScreen()); enter(topScreen(), { back: true }); }); });
  on('btnSwitchAcct', 'click', async function () { if (drive2.connected) { infoBox('Conta principal em uso', PRIM_MSG); return; } try { await N.call('drive.signOut'); } catch (e) { } drive = { connected: false }; connectDrive().then(function () { drawAccount(); }); });
  on('btnRestoreGo', 'click', startRestoreFlow);
  on('btnRestorePass', 'click', runRestore);
  on('btnRsCancel', 'click', function () { confirmBox('Cancelar restauração?', 'A restauração será interrompida.', 'Cancelar restauração', function () { N.call('drive.cancel').catch(function () { }); }); });
  on('btnRdOpen', 'click', function () { if (unlocked) { resetToGallery(); } else if (app.sec.hasPin) askPin('Confirmar identidade', 'Digite seu PIN para continuar.', openGallery); else { stack = ['calendar']; showScreen('calendar'); drawCalendar(); toast('Defina um PIN para acessar a galeria.'); go('advanced'); } });
  on('btnCheckUpdate', 'click', function () { toast('Verificando...'); N.call('update.check', { manual: true }).then(function (r) { toast(r && r.msg ? r.msg : 'Pronto'); }).catch(function () { toast('Não foi possível verificar agora.'); }); });
  /* modal: fecha ao tocar fora */
  $('modalBg').addEventListener('click', function (e) { if (e.target === $('modalBg')) closeModal(); });
}
function finishFirstRun() { app.firstRun = false; saveApp(); stack = ['calendar']; showScreen('calendar'); drawCalendar(); }

/* ---------- eventos do Android ---------- */
evHandlers.pause = function (p) { if (vid) vid.pause(); if (unlocked && !(p && p.ext)) needLock = true; };
evHandlers.resume = async function () {
  if (mode !== 'main') return;
  if (needLock && unlocked && app.settings.lockOnExit) { unlocked = false; xferHide(); needLock = false; stack = ['calendar']; if (app.sec.hasPin) { stack.push('lockScreen'); showScreen('lockScreen'); enter('lockScreen', {}); } else { showScreen('calendar'); drawCalendar(); } }
  needLock = false;
  var t = topScreen(); try { await loadAll(); } catch (e) { }
  if (t === 'permissions') drawPermissions();
  if (!qs('.screen.active')) showScreen('calendar');
  if (['calendar', 'gallery', 'allMedia'].indexOf(t) >= 0) enter(t, { back: true });
  scheduleReminders();
};
evHandlers.back = function () {
  if ($('modalBg').classList.contains('show')) { closeModal(); return; }
  if ($('drawer') && $('drawer').classList.contains('open')) { closeDrawer(); return; }
  if ($('pickerSheet') && $('pickerSheet').classList.contains('open')) { closePicker(); return; }
  var t = topScreen();
  if (t === 'videoPlayer' && $('videoPlayer').classList.contains('fullscreen-video')) { plFull(false); return; }
  if (mode === 'share') { N.call('app.finish'); return; }
  if (t === 'calendar') { N.call('app.moveToBack').catch(function () { }); return; }
  if (t === 'gallery') { exitGallery(false); return; }
  if (t === 'backupProgress' || t === 'importProgress' || t === 'restoreProgress') return;
  if (t === 'permissions' && app.firstRun) { finishFirstRun(); return; }
  if (t === 'lockScreen') { stack = ['calendar']; showScreen('calendar'); drawCalendar(); return; }
  back();
};
evHandlers.pickAlbum = function () { };

/* ---------- início ---------- */
async function boot() {
  mode = (new URLSearchParams(location.search)).get('mode') === 'share' ? 'share' : 'main';
  try { await loadAll(); } catch (e) { }
  document.documentElement.style.setProperty('--blue', app.settings.eventColor);
  if (mode === 'share') { await shareMode(); return; }
  wire();
  var c = $('cfgMonth'); if (c) fillAccess();
  drawCalendar(); drawYear();
  purgeOld();
  syncSecure();
  N.call('share.setEnabled', { on: !!app.settings.phoneGallery }).catch(function () { });
  scheduleReminders();
  N.call('icon.update', { dyn: app.settings.dynIcon !== false }).catch(function () { });
  if (app.firstRun) { stack = ['calendar', 'permissions']; showScreen('permissions'); enter('permissions', {}); }
  setTimeout(function () { N.call('update.check', { manual: false }).catch(function () { }); }, 4000);
  refreshDrive();
}
/* ---------- olhinho (mostrar/ocultar) em todos os campos de PIN e senha ---------- */
(function () {
  var EYE = '<img src="assets/icons/eye-open.png" alt="" draggable="false">';
  var EYE_OFF = '<img src="assets/icons/eye-closed.png" alt="" draggable="false">';
  var st = document.createElement('style');
  st.textContent = '.eyewrap{position:relative;display:block}.eyewrap>input{padding-right:48px!important}.eyebtn{position:absolute;top:0;bottom:0;right:2px;width:44px;margin:0;padding:0;border:0;background:none;display:grid;place-items:center;-webkit-tap-highlight-color:transparent}.eyebtn:active img{opacity:1}';
  document.head.appendChild(st);
  function setShown(inp, btn, on) { inp.type = on ? 'text' : 'password'; btn.innerHTML = on ? EYE : EYE_OFF; btn.setAttribute('aria-label', on ? 'Ocultar' : 'Mostrar'); inp.dataset.shown = on ? '1' : ''; }
  function addEye(inp) {
    if (inp.dataset.eye) return; inp.dataset.eye = '1';
    var cs = getComputedStyle(inp), w = document.createElement('span'); w.className = 'eyewrap';
    w.style.margin = cs.margin; inp.style.margin = '0'; if (cs.width && /calc|%/.test(inp.style.width || '') === false) inp.style.width = '100%';
    inp.setAttribute('autocomplete', 'off');
    var b = document.createElement('button'); b.type = 'button'; b.className = 'eyebtn'; setShown(inp, b, false);
    var tap = function (e) { e.preventDefault(); e.stopPropagation(); var on = inp.type === 'password'; setShown(inp, b, on); try { inp.focus(); var l = inp.value.length; inp.setSelectionRange(l, l); } catch (x) { } };
    b.addEventListener('pointerdown', function (e) { e.preventDefault(); });
    b.addEventListener('click', tap);
    inp.parentNode.insertBefore(w, inp); w.appendChild(inp); w.appendChild(b);
  }
  function scan(root) { var l = (root || document).querySelectorAll ? (root || document).querySelectorAll('input[type=password]') : []; for (var i = 0; i < l.length; i++) addEye(l[i]); }
  function hideAll() { var l = document.querySelectorAll('input[data-eye]'); for (var i = 0; i < l.length; i++) { var b = l[i].parentNode && l[i].parentNode.querySelector('.eyebtn'); if (b && l[i].type === 'text') setShown(l[i], b, false); } }
  function go() {
    scan(document);
    new MutationObserver(function (ms) { for (var i = 0; i < ms.length; i++) for (var j = 0; j < ms[i].addedNodes.length; j++) { var n = ms[i].addedNodes[j]; if (n.nodeType === 1) { if (n.matches && n.matches('input[type=password]')) addEye(n); else scan(n); } } }).observe(document.body, { childList: true, subtree: true });
    document.addEventListener('visibilitychange', function () { if (document.hidden) hideAll(); });
  }
  if (document.body) go(); else document.addEventListener('DOMContentLoaded', go);
})();

/* ---------- V9: icones do pacote DawnloadVdo + progresso e armazenamento em tempo real ---------- */
var SKINP = 'assets/sheet/ic/';
var SKINN = { 'chevron-left': 'b_voltar', back: 'b_voltar', 'arrow-left': 'seta_esq', 'chevron-right': 'seta_dir', search: 'buscar', more: 'mais_opcoes', 'check-circle': 'circulo_check', trash: 'lixeira', share: 'b_share', grid: 'grade', list: 'lista', menu: 'lista', play: 'play', pause: 'pause', image: 'imagem', gallery: 'imagem', home: 'inicio', globe: 'globo', download: 'baixar', folder: 'pasta', settings: 'configuracoes', star: 'estrela', info: 'informacao', x: 'fechar', cloud: 'nuvem', clock: 'relogio', refresh: 'atualizar', 'hard-drive': 'disco', video: 'video', bell: 'sino', wifi: 'wifi', shield: 'escudo', 'shield-check': 'escudo_check', lock: 'cadeado_fechado', upload: 'enviar_nuvem', plus: 'adicionar', circle: 'circulo', 'circle-outline': 'circulo', check: 'check', filter: 'ordenar', sort: 'ordenar', edit: 'editar', exit: 'sair', calendar: 'calendario', user: 'usuario', eye: 'olho_aberto', 'rewind-10': 'voltar10', 'forward-10': 'avancar10', fullscreen: 'tela_cheia' };
var SKIN_SCREENS = ['gallery', 'allMedia', 'favorites', 'albumDetail', 'selectItems', 'trash', 'gallerySearch', 'galleryMenu', 'gallerySettings', 'backup', 'import', 'storageSettings', 'photoViewer', 'videoPlayer', 'mediaDetails', 'backupProgress', 'backupDone', 'backupError', 'restoreProgress', 'restoreDone', 'exitConfirm'];
function skinIcons(root) {
  var l = (root || document).querySelectorAll ? (root || document).querySelectorAll('img[src^="assets/icons/"][src$=".svg"]') : [];
  for (var i = 0; i < l.length; i++) {
    var im = l[i], sc = im.closest ? im.closest('.screen') : null;
    if (!sc || SKIN_SCREENS.indexOf(sc.id) < 0) continue;
    
    var n = im.getAttribute('src').replace('assets/icons/', '').replace('.svg', '');
    if (SKINN[n]) { im.src = SKINP + SKINN[n] + '.png'; im.classList.add('dw2'); }
  }
}
function fmtEta(sec) { sec = Math.round(sec); return sec < 60 ? sec + 's' : Math.round(sec / 60) + ' min'; }
var XF = { kind: null, t0: 0, tm: 0 };
var XF_TITLE = { imp: 'Salvando na galeria', bk: 'Enviando ao Drive', dl: 'Baixando do Drive', rs: 'Restaurando do Drive' };
function xferHide() { var e = $('xfer'); if (e) e.classList.add('hide'); XF.kind = null; qa('.stmeter .stm-xf').forEach(function (x) { x.style.display = 'none'; }); }
function xferFromProg(p) {
  var k = p.kind, e = $('xfer'); if (!XF_TITLE[k] || !e) return;
  if (!unlocked) { e.classList.add('hide'); return; }
  var bytes, total;
  if (k === 'imp') { bytes = (imp.bytes || 0) + (p.bytes || 0); total = imp.totalBytes || 0; }
  else if (k === 'rs') { bytes = p.done || 0; total = p.total || 0; }
  else { bytes = p.bytes || 0; total = p.totalBytes || 0; }
  if (XF.kind !== k) { XF.kind = k; XF.t0 = Date.now(); }
  e.classList.remove('hide');
  var pct = total ? Math.min(100, Math.round(bytes * 100 / total)) : 0;
  $('xfTitle').textContent = XF_TITLE[k]; $('xfPct').textContent = total ? pct + '%' : ''; $('xfFill').style.width = (total ? pct : 100) + '%';
  var dt = (Date.now() - XF.t0) / 1000, info;
  if (k === 'rs') info = bytes + ' de ' + total + ' arquivos';
  else { var sp = dt > 1 ? bytes / dt : 0; info = fmtBytes(bytes) + (total ? ' de ' + fmtBytes(total) : '') + (sp ? ' · ' + fmtBytes(sp) + '/s' : '') + (sp && total > bytes ? ' · faltam ~' + fmtEta((total - bytes) / sp) : ''); }
  $('xfInfo').textContent = info;
  qa('.stmeter .stm-xf').forEach(function (x) { x.style.display = ''; x.textContent = XF_TITLE[k] + ' ' + (total ? pct + '% · ' : '') + info; });
  clearTimeout(XF.tm); XF.tm = setTimeout(xferHide, total && bytes >= total ? 2500 : 20000);
  drawMeter();
}
function meterHtml() { return '<div class="stmeter"><div class="stm-h"><b>Armazenamento</b><span class="stm-live">AO VIVO</span></div><div class="stm-bar"><i class="stm-l"></i><i class="stm-c"></i></div><div class="stm-leg"><span><u class="dl"></u>No aparelho <b class="vl"></b></span><span><u class="dc"></u>No Drive <b class="vc"></b></span></div><small class="stm-xf" style="display:none"></small><div class="stm-drv"></div><div class="stm-bar thin"><i class="stm-d"></i></div><small class="stm-dev"></small></div>'; }
function mountMeters() { ['gallery', 'backup', 'storageSettings'].forEach(function (id) { var b = document.querySelector('#' + id + ' .body'); if (b && !b.querySelector('.stmeter')) b.insertAdjacentHTML('afterbegin', meterHtml()); }); }
var meterBusy = false;
async function drawMeter() {
  var t = topScreen(); if (['gallery', 'backup', 'storageSettings'].indexOf(t) < 0 || meterBusy || !meta) return;
  meterBusy = true;
  try {
    mountMeters(); driveQuota(false); fillQuota();
    var loc = 0, cl = 0; meta.items.forEach(function (i) { if (localSet && !localSet[i.id]) cl += i.size; else loc += i.size; });
    var free = 0, tot = 0; try { var s = await N.call('storage.info'); free = s.free; tot = s.total; } catch (e) { }
    var g = loc + cl;
    qa('.stmeter').forEach(function (m) {
      qs('.stm-l', m).style.width = g ? (loc * 100 / g) + '%' : '0%'; qs('.stm-c', m).style.width = g ? (cl * 100 / g) + '%' : '0%';
      qs('.vl', m).textContent = fmtBytes(loc); qs('.vc', m).textContent = fmtBytes(cl);
      qs('.stm-d', m).style.width = tot ? Math.round((tot - free) * 100 / tot) + '%' : '0%';
      qs('.stm-dev', m).textContent = tot ? 'Aparelho: ' + fmtBytes(tot - free) + ' usados de ' + fmtBytes(tot) + ' · ' + fmtBytes(free) + ' livres' : '';
    });
  } finally { meterBusy = false; }
}
(function () {
  function start() {
    skinIcons(document);
    new MutationObserver(function (ms) { for (var i = 0; i < ms.length; i++) for (var j = 0; j < ms[i].addedNodes.length; j++) { var n = ms[i].addedNodes[j]; if (n.nodeType === 1) skinIcons(n.parentNode || n); } }).observe(document.body, { childList: true, subtree: true });
    setInterval(drawMeter, 1500);
  }
  if (document.body) start(); else document.addEventListener('DOMContentLoaded', start);
})();
/* v15: renomear no proprio cartao do audio, cota do Drive e segunda conta */
function renameItem(id) {
  var it = itemById(id); if (!it) return;
  var m = /(\.[A-Za-z0-9]{1,5})$/.exec(it.name), ext = m ? m[1] : '', base = ext ? it.name.slice(0, -ext.length) : it.name;
  modalHtml('<h3>Renomear arquivo</h3><input class="field" id="fieldRenameItem" value="' + esc(base) + '"><div class="actions"><button class="secondary" id="mCancel">Cancelar</button><button class="primary" id="mOk">Salvar</button></div>');
  $('mCancel').onclick = closeModal;
  $('mOk').onclick = function () { var n = $('fieldRenameItem').value.trim().replace(/[\\/:*?"<>|]/g, ''); if (n) { it.name = n + ext; saveMeta(); } closeModal(); try { redrawGalleryNow(); } catch (e) { } try { if (topScreen() === 'selectItems') drawSelect(); } catch (e) { } };
}
document.addEventListener('click', function (e) { var t = e.target && e.target.closest ? e.target.closest('[data-ren]') : null; if (!t) return; e.stopPropagation(); e.preventDefault(); renameItem(t.getAttribute('data-ren')); }, true);
var drive2 = { connected: false };
async function refreshDrive2() { try { drive2 = await N.call('drive.status', { slot: 2 }); } catch (e) { drive2 = { connected: false }; } }
var DQ = { t: 0, a: null, busy: false };
function quotaTxt(a) { if (!a) return ''; if (a.error) return 'Armazenamento indisponível agora'; return a.limit ? fmtBytes(a.usage) + ' de ' + fmtBytes(a.limit) + ' usados · ' + fmtBytes(Math.max(0, a.limit - a.usage)) + ' livres' : fmtBytes(a.usage) + ' usados'; }
function fillQuota() {
  var q1 = null, q2 = null; (DQ.a || []).forEach(function (a) { if (a.slot === 2) q2 = a; else q1 = a; });
  if ($('drvQ1')) $('drvQ1').textContent = quotaTxt(q1); if ($('drvQ2')) $('drvQ2').textContent = quotaTxt(q2);
  var h = (DQ.a || []).map(function (a) { return (a.slot === 2 ? 'Drive 2: ' : 'Drive 1: ') + quotaTxt(a); }).join('<br>');
  qa('.stmeter .stm-drv').forEach(function (x) { x.innerHTML = h; });
}
async function driveQuota(force) {
  if (DQ.busy || (!force && Date.now() - DQ.t < 60000)) return; DQ.busy = true;
  try { await refreshDrive(); if (drive && drive.connected) { var r = await N.call('drive.quota'); DQ.a = r.accounts || []; } else DQ.a = []; } catch (e) { }
  DQ.t = Date.now(); DQ.busy = false; fillQuota();
}
async function addSecondary() {
  await refreshDrive();
  if (!drive.connected) { toast('Conecte primeiro a conta principal.'); return; }
  try { toast('Escolha a segunda conta no navegador e volte ao app'); var r = await N.call('drive.signIn', { slot: 2 }); drive2 = { connected: true, email: r.email }; DQ.t = 0; toast('Conta secundária conectada'); N.call('drive.scan').catch(function () { }); if (topScreen() === 'backup') drawBackup(); }
  catch (e) { infoBox('Não foi possível conectar', e.message || 'Tente novamente.'); }
}
/* v14: segurar o dedo numa mídia ja inicia a selecao */
(function () {
  var tm = 0, sx = 0, sy = 0, blockT = 0;
  var GR = { recent: 1, allGrid: 1, favGrid: 1, albumGrid: 1 };
  function cancel() { clearTimeout(tm); tm = 0; }
  document.addEventListener('touchstart', function (e) {
    var t = e.target && e.target.closest ? e.target.closest('.media[data-id]') : null; cancel();
    if (!t || !t.closest('#recent,#allGrid,#favGrid,#albumGrid') || !e.touches || e.touches.length !== 1) return;
    sx = e.touches[0].clientX; sy = e.touches[0].clientY; var id = t.getAttribute('data-id');
    tm = setTimeout(function () { tm = 0; blockT = Date.now(); try { navigator.vibrate && navigator.vibrate(15); } catch (x) { } window.__pendSel = {}; window.__pendSel[id] = true; go('selectItems'); }, 450);
  }, { passive: true });
  document.addEventListener('touchmove', function (e) { if (tm && e.touches[0] && (Math.abs(e.touches[0].clientX - sx) > 10 || Math.abs(e.touches[0].clientY - sy) > 10)) cancel(); }, { passive: true });
  ['touchend', 'touchcancel'].forEach(function (n) { document.addEventListener(n, cancel, { passive: true }); });
  document.addEventListener('click', function (e) { if (Date.now() - blockT < 800) { e.stopPropagation(); e.preventDefault(); } }, true);
  document.addEventListener('contextmenu', function (e) { if (e.target && e.target.closest && e.target.closest('.media')) e.preventDefault(); });
})();
window.__app = { get state() { return { app: app, meta: meta, stack: stack, unlocked: unlocked }; } };
if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot); else boot();
})();

/* v13: trava de zoom (pinca / gesto) */
(function () { var stop = function (e) { e.preventDefault(); };
  ['gesturestart', 'gesturechange', 'gestureend'].forEach(function (n) { document.addEventListener(n, stop, { passive: false }); });
  document.addEventListener('touchmove', function (e) { if (e.touches && e.touches.length > 1) e.preventDefault(); }, { passive: false });
  document.addEventListener('wheel', function (e) { if (e.ctrlKey) e.preventDefault(); }, { passive: false }); })();
