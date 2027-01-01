const { parse } = require('csv-parse/sync');
const { upsertCredential, MAX_CREDENTIALS } = require('./credentials.cjs');
const { NativeActionError } = require('./action-errors.cjs');

const MAX_CSV_BYTES = 2 * 1024 * 1024;
const MAX_CSV_ROWS = 10000;
const HEADER_ERROR = '请选择包含 name,url,username,password（可选 note）表头的 Chrome 密码 CSV';
const FORMAT_ERROR = 'CSV 格式无效，请检查分隔符和双引号；未导入任何密码';
const accountKey = row => JSON.stringify([new URL(row.url).origin, row.username]);

function planCredentialCsv(text, current, options = {}) {
  if (typeof text !== 'string' || Buffer.byteLength(text, 'utf8') > MAX_CSV_BYTES)
    throw new NativeActionError('CAPACITY_EXCEEDED', '密码 CSV 不能超过 2 MiB');
  let records;
  try {
    records = parse(text, { columns: false, bom: true, skip_empty_lines: true, relax_column_count: true, record_delimiter: ['\r\n', '\n', '\r'],
      max_record_size: 16384, to: MAX_CSV_ROWS + 2 });
  } catch { throw new NativeActionError('INVALID_INPUT', FORMAT_ERROR); }
  if (!records.length) throw new NativeActionError('INVALID_INPUT', HEADER_ERROR);
  const header = records.shift().map(field => field.trim().toLowerCase());
  if (header.length < 4 || header.length > 5 || new Set(header).size !== header.length ||
      !['name', 'url', 'username', 'password'].every(key => header.includes(key)) ||
      header.some(key => !['name', 'url', 'username', 'password', 'note'].includes(key)))
    throw new NativeActionError('INVALID_INPUT', HEADER_ERROR);
  if (records.length > MAX_CSV_ROWS) throw new NativeActionError('CAPACITY_EXCEEDED', '密码 CSV 最多包含 10000 条记录，未导入任何密码');
  const counts = { total: records.length, added: 0, duplicate: 0, conflict: 0, invalid: 0, capacity: 0 };
  const seen = new Map(current.map(row => [accountKey(row), row.password]));
  const additions = [];
  for (const fields of records) {
    if (fields.length !== header.length) { counts.invalid++; continue; }
    const input = Object.fromEntries(header.map((key, index) => [key, fields[index]]));
    let row;
    try {
      if (input.name.length > 80 || /[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/.test(input.name)) throw new Error();
      [row] = upsertCredential([], { label: input.name, url: input.url, username: input.username,
        password: input.password, note: input.note ?? '' }, options);
    } catch { counts.invalid++; continue; }
    const key = accountKey(row);
    if (seen.has(key)) { counts[seen.get(key) === row.password ? 'duplicate' : 'conflict']++; continue; }
    seen.set(key, row.password);
    if (current.length + additions.length >= MAX_CREDENTIALS) { counts.capacity++; continue; }
    additions.push(row); counts.added++;
  }
  return { rows: [...current, ...additions], counts };
}

function credentialCsvSummary(counts) {
  return `新增 ${counts.added} 条；跳过重复 ${counts.duplicate} 条、冲突 ${counts.conflict} 条、无效 ${counts.invalid} 条、超出容量 ${counts.capacity} 条。`;
}

module.exports = { MAX_CSV_BYTES, MAX_CSV_ROWS, planCredentialCsv, credentialCsvSummary };
