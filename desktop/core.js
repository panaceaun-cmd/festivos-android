// Pure logic of the Windows app (no Electron here, so it can be tested with plain Node):
// reminder dates (same rules as the Android/iPhone apps) and birthdays from a contacts file (.vcf / .csv).
'use strict';

// ---------- dates ----------
function parseISO(s) {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(String(s || ''));
  return m ? new Date(+m[1], +m[2] - 1, +m[3]) : null;
}
function isoDay(d) {
  return d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0') + '-' + String(d.getDate()).padStart(2, '0');
}
function daysInMonth(y, m) { return new Date(y, m + 1, 0).getDate(); }

// +1 week / month / year; a missing day (31 April, 29 February) becomes the last day of the month, like Android
function addUnit(d, rec) {
  if (rec === 'weekly') return new Date(d.getFullYear(), d.getMonth(), d.getDate() + 7);
  let y = d.getFullYear(), m = d.getMonth();
  if (rec === 'monthly') { m += 1; if (m > 11) { m = 0; y += 1; } } else { y += 1; }
  return new Date(y, m, Math.min(d.getDate(), daysInMonth(y, m)));
}

function fireFor(anchor, a) {
  const [hh, mm] = String(a.time || '09:00').split(':').map(x => parseInt(x, 10) || 0);
  return new Date(anchor.getFullYear(), anchor.getMonth(), anchor.getDate() - (a.advance || 0), hh, mm, 0, 0);
}

// first moment >= after when the alarm rings, with the event date of that occurrence; null when it is over
function nextFire(a, after) {
  let anchor = parseISO(a.anchor);
  if (!anchor) return null;
  let f = fireFor(anchor, a), n = 0;
  while (f < after && a.recurrence && a.recurrence !== 'none' && n < 5000) {
    anchor = addUnit(anchor, a.recurrence);
    f = fireFor(anchor, a);
    n++;
  }
  return f >= after ? { fire: f, anchor } : null;
}

// alarms whose moment came between lastCheck and now (late ones up to maxLateMs, e.g. after sleep)
function dueAlarms(alarms, lastCheck, now, maxLateMs) {
  const out = [];
  for (const [id, a] of Object.entries(alarms)) {
    const nf = nextFire(a, lastCheck);
    if (nf && nf.fire <= now && now - nf.fire <= maxLateMs) out.push({ id, alarm: a, fire: nf.fire, anchor: nf.anchor });
  }
  return out.sort((x, y) => x.fire - y.fire);
}

function bodyFor(a) {
  if (a.note) return a.note;
  return a.advance === 0 ? '¡Es hoy!' : a.advance === 1 ? 'Mañana' : 'En ' + a.advance + ' días';
}

// ---------- birthdays from a contacts file ----------
function decodeQP(s) {
  const bytes = [];
  for (let i = 0; i < s.length; i++) {
    if (s[i] === '=' && /^[0-9A-Fa-f]{2}$/.test(s.substr(i + 1, 2))) { bytes.push(parseInt(s.substr(i + 1, 2), 16)); i += 2; }
    else bytes.push(...Buffer.from(s[i], 'utf8'));
  }
  return Buffer.from(bytes).toString('utf8');
}
function unescapeVC(s) { return s.replace(/\\n/gi, ' ').replace(/\\([,;\\])/g, '$1').trim(); }

// "1990-05-12", "19900512", "--05-12", "--0512", "1990-05-12T00:00:00Z", "12.05.1990", "5/12/1990"
// dayFirst: in "a/b/yyyy" a is the day (Spanish, European files) instead of the month (US files)
function parseDate(raw, dayFirst) {
  const s = String(raw || '').trim();
  let m;
  if ((m = /^(\d{4})-?(\d{2})-?(\d{2})/.exec(s))) return { year: +m[1], month: +m[2], day: +m[3] };
  if ((m = /^--(\d{2})-?(\d{2})/.exec(s))) return { year: null, month: +m[1], day: +m[2] };
  if ((m = /^(\d{1,2})\.(\d{1,2})\.(\d{2,4})$/.exec(s))) return { year: +m[3] < 100 ? 1900 + +m[3] : +m[3], month: +m[2], day: +m[1] };
  if ((m = /^(\d{1,2})\/(\d{1,2})\/(\d{4})$/.exec(s))) {
    const a = +m[1], b = +m[2];
    const df = a > 12 ? true : b > 12 ? false : !!dayFirst;
    return df ? { year: +m[3], month: b, day: a } : { year: +m[3], month: a, day: b };
  }
  return null;
}
function valid(d) {
  return d && d.month >= 1 && d.month <= 12 && d.day >= 1 && d.day <= 31;
}
function cleanYear(y) { return y && y > 1800 && y !== 1604 && y <= new Date().getFullYear() ? y : null; }

function parseVCards(text) {
  // quoted-printable soft breaks, then folded lines
  const lines = String(text).replace(/=\r?\n/g, '').replace(/\r?\n[ \t]/g, '').split(/\r?\n/);
  const out = [];
  let cur = null;
  for (const line of lines) {
    const i = line.indexOf(':');
    if (i < 0) continue;
    const head = line.slice(0, i), value = line.slice(i + 1);
    const parts = head.split(';');
    const prop = parts[0].replace(/^item\d+\./i, '').toUpperCase();
    const qp = parts.some(p => /ENCODING=QUOTED-PRINTABLE/i.test(p));
    const val = qp ? decodeQP(value) : value;
    if (prop === 'BEGIN' && /VCARD/i.test(value)) cur = {};
    else if (prop === 'END' && cur) {
      const name = cur.fn || cur.n || cur.org || '';
      const d = parseDate(cur.bday);
      if (name && valid(d)) {
        const omitYear = /X-APPLE-OMIT-YEAR/i.test(cur.bdayHead || '');
        out.push({ name, month: d.month, day: d.day, year: omitYear ? null : cleanYear(d.year) });
      }
      cur = null;
    } else if (cur) {
      if (prop === 'FN') cur.fn = unescapeVC(val);
      else if (prop === 'N' && !cur.n) {
        const [last, first, middle] = val.split(';').map(unescapeVC);
        cur.n = [first, middle, last].filter(Boolean).join(' ');
      } else if (prop === 'ORG' && !cur.org) cur.org = unescapeVC(val.split(';')[0]);
      else if (prop === 'BDAY') { cur.bday = val; cur.bdayHead = head; }
    }
  }
  return out;
}

function parseCSVRows(text) {
  const s = String(text).replace(/^\uFEFF/, '');
  // separator = the one used in the header line (Excel in Spain writes ";", Google/Outlook ",")
  const first = s.split(/\r?\n/, 1)[0];
  const count = ch => first.split(ch).length - 1;
  const sep = [',', ';', '\t'].sort((a, b) => count(b) - count(a))[0];
  const rows = [];
  let row = [], field = '', q = false;
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (q) {
      if (c === '"') { if (s[i + 1] === '"') { field += '"'; i++; } else q = false; }
      else field += c;
    } else if (c === '"') q = true;
    else if (c === sep) { row.push(field); field = ''; }
    else if (c === '\n' || c === '\r') {
      if (c === '\r' && s[i + 1] === '\n') i++;
      row.push(field); field = '';
      if (row.some(x => x !== '')) rows.push(row);
      row = [];
    } else field += c;
  }
  row.push(field);
  if (row.some(x => x !== '')) rows.push(row);
  return rows;
}

function parseCSV(text) {
  const rows = parseCSVRows(text);
  if (rows.length < 2) return [];
  const head = rows[0].map(h => h.trim().toLowerCase());
  const col = names => head.findIndex(h => names.includes(h));
  const iBday = col(['birthday', 'cumpleaños', 'fecha de nacimiento', 'день рождения', 'geburtstag', 'anniversaire', 'compleanno']);
  if (iBday < 0) return [];
  const iName = col(['name', 'display name', 'nombre', 'имя', 'full name']);
  const iFirst = col(['first name', 'given name', 'nombre de pila']);
  const iMiddle = col(['middle name', 'additional name']);
  const iLast = col(['last name', 'family name', 'apellidos']);
  // "a/b/yyyy": a number > 12 in the first place anywhere means day/month; in the second, month/day;
  // otherwise Spanish/European column names mean day/month
  let dayFirst = /cumplea|nombre|apellido|день|geburt|anniv|compleanno|naissance/.test(head.join(' '));
  for (const r of rows.slice(1)) {
    const m = /^(\d{1,2})\/(\d{1,2})\/\d{4}$/.exec(String(r[iBday] || '').trim());
    if (m && +m[1] > 12) { dayFirst = true; break; }
    if (m && +m[2] > 12) { dayFirst = false; break; }
  }
  const out = [];
  for (const r of rows.slice(1)) {
    const d = parseDate(r[iBday], dayFirst);
    if (!valid(d)) continue;
    let name = iName >= 0 ? (r[iName] || '').trim() : '';
    if (!name) name = [iFirst, iMiddle, iLast].filter(i => i >= 0).map(i => (r[i] || '').trim()).filter(Boolean).join(' ');
    else if (iLast >= 0 && iFirst < 0) {
      // "Nombre" + "Apellidos" (Spanish Excel): the name column holds only the first name
      const last = (r[iLast] || '').trim();
      if (last && !name.includes(last)) name += ' ' + last;
    }
    if (!name) continue;
    out.push({ name, month: d.month, day: d.day, year: cleanYear(d.year) });
  }
  return out;
}

// any contacts file -> [{name, month, day, year?}] without duplicates
function parseContacts(text) {
  const list = /BEGIN:VCARD/i.test(text) ? parseVCards(text) : parseCSV(text);
  const seen = new Set(), out = [];
  for (const b of list) {
    const k = b.name.toLowerCase() + '|' + b.month + '|' + b.day;
    if (seen.has(k)) continue;
    seen.add(k);
    const o = { name: b.name, month: b.month, day: b.day };
    if (b.year) o.year = b.year;
    out.push(o);
  }
  return out;
}

// bytes of a contacts file -> text: UTF-8 (with or without BOM), UTF-16, or Windows ANSI (Excel/Outlook in Spain)
function decodeText(buf) {
  if (buf[0] === 0xFF && buf[1] === 0xFE) return buf.toString('utf16le').replace(/^\uFEFF/, '');
  if (buf[0] === 0xFE && buf[1] === 0xFF) { const b = Buffer.from(buf); b.swap16(); return b.toString('utf16le').replace(/^\uFEFF/, ''); }
  const utf8 = buf.toString('utf8');
  if (!utf8.includes('\uFFFD')) return utf8;
  return new TextDecoder('windows-1252').decode(buf);
}

module.exports = { decodeText, parseISO, isoDay, addUnit, nextFire, dueAlarms, bodyFor, parseDate, parseVCards, parseCSV, parseContacts };
