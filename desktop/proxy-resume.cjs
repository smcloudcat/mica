const fs = require('node:fs');
const MAX_BYTES = 16 * 1024;

function target(profiles, profileId, node) {
  const profile = profiles.find(row => row?.id === profileId);
  if (!profile || typeof node !== 'string' || !node || !Array.isArray(profile.nodes) || !profile.nodes.some(row => row?.name === node)) return null;
  return { profile, node };
}

// Invalid saved intent must not silently turn a protected startup into direct access.
function readProxyResume(file, profiles, legacy) {
  let fd;
  try {
    if (fs.lstatSync(file).isSymbolicLink()) return { requested: true, target: null };
    fd = fs.openSync(file, 'r');
    const stat = fs.fstatSync(fd);
    if (!stat.isFile() || stat.size > MAX_BYTES) return { requested: true, target: null };
    const bytes = Buffer.alloc(MAX_BYTES + 1);
    let length = 0;
    while (length < bytes.length) {
      const count = fs.readSync(fd, bytes, length, bytes.length - length, null);
      if (!count) break;
      length += count;
    }
    if (length > MAX_BYTES) return { requested: true, target: null };
    const saved = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes.subarray(0, length)));
    if (saved?.version !== 1 || typeof saved.enabled !== 'boolean') return { requested: true, target: null };
    return saved.enabled ? { requested: true, target: target(profiles, saved.profileId, saved.node) }
      : { requested: false, target: null };
  } catch (error) {
    if (error.code !== 'ENOENT') return { requested: true, target: null };
    // Older installations only retained the guard's profile ID and its saved selection.
    if (!legacy) return { requested: false, target: null };
    const profile = profiles.find(row => row?.id === legacy.profileId);
    return { requested: true, target: target(profiles, profile?.id, profile?.selected) };
  } finally {
    if (fd !== undefined) fs.closeSync(fd);
  }
}

module.exports = { readProxyResume };
