const path = require('node:path');
const { execFile } = require('node:child_process');
const MAX = 2 * 1024 * 1024;

function decoderPath(packaged) {
  const windows = process.platform === 'win32';
  const dir = packaged ? path.join(process.resourcesPath, 'mihomo')
    : path.resolve(__dirname, '../resources/mihomo', windows ? 'windows' : 'host');
  return path.join(dir, windows ? 'subscription.exe' : 'subscription');
}

let running = false;
async function decodeSubscription(body, mode = 'auto', password = '', packaged = false) {
  if (!Buffer.isBuffer(body) || body.length > MAX) throw new Error('订阅不能超过 2 MiB');
  if (!['auto', 'base64', 'aes', 'age'].includes(mode)) throw new Error('未知订阅格式');
  if (typeof password !== 'string' || Buffer.byteLength(password) > 1024 || /[\r\n\0]/.test(password))
    throw new Error('订阅密码过长或含有无效字符');
  if (running) throw new Error('正在解析订阅，请稍后重试');
  running = true;
  const secret = Buffer.from(password + '\n');
  try {
    return await new Promise((resolve, reject) => {
      const child = execFile(decoderPath(packaged), [mode], {
        windowsHide: true, timeout: 30000, maxBuffer: MAX, encoding: 'buffer',
        env: { SystemRoot: process.env.SystemRoot, GOTRACEBACK: 'none' },
      }, (error, bytes) => {
        if (!error) return resolve(bytes.toString('utf8'));
        if (error.code === 2 && bytes.length > 0 && bytes.length < 200) return reject(new Error(bytes.toString('utf8')));
        reject(new Error(error.killed ? '订阅解码超时' : '订阅解码器不可用，请检查安装文件'));
      });
      child.stdin.on('error', () => reject(new Error('订阅解码器通信失败')));
      child.stdin.write(secret);
      child.stdin.end(body);
    });
  } finally {
    secret.fill(0);
    running = false;
  }
}

module.exports = { decodeSubscription };
