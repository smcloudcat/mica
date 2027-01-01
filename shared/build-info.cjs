const CHANNELS = new Set(['local', 'dev', 'stable']);

function parseBuildInfo(value, version) {
  if (typeof version !== 'string' || !/^\d+\.\d+\.\d+(?:-dev)?$/.test(version) || !value || typeof value !== 'object' || value.schemaVersion !== 1 ||
      value.version !== version.replace(/-dev$/, '') || !CHANNELS.has(value.channel) ||
      typeof value.id !== 'string' || !/^\d{8}T\d{6}Z-[a-f0-9]{12}-[a-f0-9]{12}$/.test(value.id) ||
      typeof value.sourceSha256 !== 'string' || !/^[a-f0-9]{64}$/.test(value.sourceSha256) ||
      typeof value.builtAt !== 'string' || !/^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3}Z$/.test(value.builtAt) ||
      !Number.isFinite(Date.parse(value.builtAt)) || new Date(value.builtAt).toISOString() !== value.builtAt ||
      value.id.split('-')[1] !== value.sourceSha256.slice(0, 12)) return null;
  const stamp = value.builtAt.replace(/[-:]/g, '').replace(/\.\d{3}Z$/, 'Z');
  if (!value.id.startsWith(stamp + '-')) return null;
  return { schemaVersion: 1, version: value.version, id: value.id, builtAt: value.builtAt,
    sourceSha256: value.sourceSha256, channel: version.endsWith('-dev') ? 'dev' : value.channel };
}

function diagnosticText({ platform, version, build, runtime = {} }) {
  const safe = value => typeof value === 'string' && /^[a-zA-Z0-9._+:-]{1,100}$/.test(value) ? value : 'unknown';
  const identity = parseBuildInfo(build, version);
  return [
    'Mica diagnostics',
    `platform: ${['windows', 'android'].includes(platform) ? platform : 'unknown'}`,
    `version: ${safe(version)}`,
    `channel: ${identity?.channel ?? (typeof version === 'string' && version.endsWith('-dev') ? 'dev' : 'local')}`,
    `buildId: ${identity?.id ?? 'unknown'}`,
    `builtAt: ${identity?.builtAt ?? 'unknown'}`,
    `sourceSha256: ${identity?.sourceSha256 ?? 'unknown'}`,
    ...['applicationId', 'engine', 'engineVersion', 'electron'].filter(key => key in runtime)
      .map(key => `${key}: ${safe(runtime[key])}`),
  ].join('\n');
}

module.exports = { parseBuildInfo, diagnosticText };
