const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const https = require('node:https');

const root = path.resolve(__dirname, '..');
const target = path.join(root, 'shared', 'rules', 'ad-domains.json');
const LABEL = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/;

// Keep the small hand-picked advertising core that predates the open-source lists.
// Some of these hosts only appear in EasyList with options such as $third-party.
const CORE = [
  'doubleclick.net', 'googleadservices.com', 'googlesyndication.com', 'googletagservices.com',
  'adservice.google.com', 'adnxs.com', 'adsrvr.org', 'amazon-adsystem.com',
  'advertising.com', 'adsystem.com', 'adform.net', 'adroll.com', 'ads-twitter.com',
  'adtechus.com', 'adtech.de', 'ads.linkedin.com', 'ads.yahoo.com', 'ads.pubmatic.com',
  'rubiconproject.com', 'openx.net', 'openx.com', 'criteo.com', 'criteo.net',
  'taboola.com', 'outbrain.com', 'moatads.com', 'casalemedia.com', 'smartadserver.com',
  'serving-sys.com', 'yieldmo.com', 'scorecardresearch.com', 'quantserve.com',
  'cpro.baidu.com', 'pos.baidu.com', 'eclick.baidu.com', 'union.baidu.com',
  'cb.baidu.com', 'cpro.baidustatic.com', 'gdt.qq.com', 'e.qq.com', 'ad.qq.com',
  'adsmind.gdtimg.com', 'tanx.com', 'alimama.com', 'mmstat.com', 'adashx.ut.taobao.com',
  'ads.sina.com.cn', 'ad.sina.com.cn', 'adimg.uve.weibo.com', 'ad.163.com',
  'ad.bilibili.com', 'ad.qun.qq.com', 'ads.union.jd.com', 'ad.sohu.com',
  'ad.xiaomi.com', 'ad.intl.xiaomi.com', 'pangolin-sdk-toutiao.com', 'pangle.io',
];

const SOURCES = [
  {
    name: 'EasyList',
    url: 'https://easylist.to/easylist/easylist.txt',
    license: 'GPL-3.0-or-later OR CC-BY-SA-3.0-or-later',
    attribution: 'The EasyList authors (https://easylist.to/)',
  },
  {
    name: 'EasyPrivacy',
    url: 'https://easylist.to/easylist/easyprivacy.txt',
    license: 'GPL-3.0-or-later OR CC-BY-SA-3.0-or-later',
    attribution: 'The EasyList authors (https://easylist.to/)',
  },
  {
    name: 'EasyList China',
    url: 'https://easylist-downloads.adblockplus.org/easylistchina.txt',
    license: 'GPL-3.0-or-later OR CC-BY-SA-3.0-or-later',
    attribution: 'The EasyList authors (https://easylist.to/)',
  },
];

function domain(raw) {
  if (typeof raw !== 'string' || raw.length > 254 || /[^A-Za-z0-9.-]/.test(raw)) return '';
  const host = raw.toLowerCase().replace(/\.$/, '');
  const labels = host.split('.');
  return host.length <= 253 && labels.length > 1 && labels.every((x) => LABEL.test(x)) &&
    /[a-z]/.test(labels.at(-1)) ? host : '';
}

// Extract only domain-scoped rules that Mica's suffix matcher can express without
// over-blocking: plain ||domain^ and pure ||domain^$third-party / $3p rules.
// Rules with other options (script/image/xhr/domain=/popup) or path/wildcard syntax are skipped.
function parseFilters(text) {
  const rules = new Set();
  const exceptions = new Set();
  for (const raw of String(text).split(/\r?\n/)) {
    const line = raw.trim();
    if (!line || line.startsWith('!') || line.startsWith('[')) continue;
    let match = /^@@\|\|([A-Za-z0-9.-]+)\^/.exec(line);
    if (match) {
      const host = domain(match[1]);
      if (host) exceptions.add(host);
      continue;
    }
    match = /^\|\|([A-Za-z0-9.-]+)\^(\$[A-Za-z0-9,=-]*)?$/.exec(line);
    if (!match) continue;
    const option = match[2] ? match[2].toLowerCase() : '';
    if (option && option !== '$third-party' && option !== '$3p') continue;
    const host = domain(match[1]);
    if (host) rules.add(host);
  }
  return { rules, exceptions };
}

function excepted(host, exceptions) {
  let candidate = host;
  while (candidate.includes('.')) {
    if (exceptions.has(candidate)) return true;
    candidate = candidate.slice(candidate.indexOf('.') + 1);
  }
  return exceptions.has(candidate);
}

function buildRules(texts, core = CORE) {
  const merged = new Set(core.map(domain).filter(Boolean));
  for (const text of texts) {
    const { rules, exceptions } = parseFilters(text);
    for (const host of rules) {
      if (!excepted(host, exceptions)) merged.add(host);
    }
  }
  return [...merged].sort();
}

function serialize(rules) {
  const rows = [];
  for (let i = 0; i < rules.length; i += 4) {
    rows.push('  ' + rules.slice(i, i + 4).map((rule) => JSON.stringify(rule)).join(', '));
  }
  return `[\n${rows.join(',\n')}\n]\n`;
}

function header(text) {
  const info = {};
  for (const line of String(text).split(/\r?\n/).slice(0, 40)) {
    const match = /^!\s*(Version|Commit|Last modified|Title):\s*(.+)$/i.exec(line.trim());
    if (match) info[match[1].toLowerCase()] = match[2];
  }
  return info;
}

async function download(url, redirects = 5) {
  return new Promise((resolve, reject) => {
    const req = https.get(url, {
      headers: {
        'User-Agent': 'Mica-ad-rules/1.0 (+https://github.com/smcloudcat/mica)',
        'Accept-Encoding': 'identity',
      },
    }, (res) => {
      if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
        res.resume();
        if (redirects <= 0) return reject(new Error('下载重定向次数过多'));
        return resolve(download(new URL(res.headers.location, url).toString(), redirects - 1));
      }
      if (res.statusCode !== 200) {
        res.resume();
        return reject(new Error(`HTTP ${res.statusCode}`));
      }
      const chunks = [];
      let size = 0;
      res.on('data', (chunk) => {
        size += chunk.length;
        if (size > 16 * 1024 * 1024) {
          req.destroy();
          reject(new Error('规则文件超过 16 MiB'));
          return;
        }
        chunks.push(chunk);
      });
      res.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
      res.on('error', reject);
    });
    req.setTimeout(60000, () => req.destroy(new Error('下载超时')));
    req.on('error', reject);
  });
}

async function main() {
  const check = process.argv.includes('--check');
  const texts = [];
  for (const source of SOURCES) {
    const text = await download(source.url);
    if (!/^\[Adblock Plus/m.test(text)) throw new Error(`${source.name} 返回的不是过滤规则`);
    const parsed = parseFilters(text);
    const info = header(text);
    console.log(`${source.name}: ${parsed.rules.size} 条域名候选，${parsed.exceptions.size} 条例外（${info.version || 'unknown'}${info.commit ? ' / ' + info.commit.slice(0, 12) : ''}）`);
    texts.push(text);
  }
  const rules = buildRules(texts);
  const output = serialize(rules);
  const current = fs.existsSync(target) ? fs.readFileSync(target, 'utf8') : '';
  const sha256 = crypto.createHash('sha256').update(output).digest('hex');
  if (check) {
    if (current !== output) throw new Error('内置广告规则与上游最新提取结果不一致，请运行 node scripts/update-ad-rules.cjs 更新');
    console.log(`AD_RULES_CURRENT ${rules.length} 条 ${sha256}`);
    return;
  }
  fs.writeFileSync(target, output);
  console.log(`AD_RULES_UPDATED ${rules.length} 条 ${sha256}`);
}

if (require.main === module) {
  main().catch((error) => {
    console.error(error.message);
    process.exitCode = 1;
  });
}

module.exports = { parseFilters, buildRules, serialize, domain, CORE, SOURCES };
