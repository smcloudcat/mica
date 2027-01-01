// Local opt-in only. Neither the address nor the password goes in shell history.
const { spawn, execFileSync } = require('node:child_process');
const path = require('node:path');
const { stdin } = process;
if (!stdin.isTTY) throw new Error('Use an interactive terminal.');

function hidden(label) {
  process.stdout.write(label + ' (hidden): ');
  let value = '';
  stdin.setRawMode(true);
  stdin.setEncoding('utf8');
  stdin.resume();
  return new Promise(resolve => {
    function onData(text) {
      for (const char of text) {
        if (char === '\x03' || value.length > 8192) process.exit(1);
        if (char === '\r' || char === '\n') {
          stdin.off('data', onData);
          stdin.setRawMode(false);
          stdin.pause();
          process.stdout.write('\n');
          resolve(value);
          return;
        }
        if (char === '\x7f' || char === '\b') value = value.slice(0, -1);
        else value += char;
      }
    }
    stdin.on('data', onData);
  });
}

async function androidCheck(serial, url, password) {
  if (!/^[a-zA-Z0-9.:_-]+$/.test(serial)) throw new Error('Invalid serial');
  const shell = ['-s', serial, 'shell', '-T'];
  const asApp = [...shell, 'run-as', 'cn.czzu.mica.dev'];
  const pipe = 'cache/mica-live.fifo';
  const adb = (...args) => execFileSync('adb', [...asApp, ...args], { windowsHide: true, timeout: 10000, stdio: 'pipe' });
  adb('mkfifo', '-m', '600', pipe);
  try {
    adb('test', '-p', pipe);
    const child = spawn('adb', [...shell, 'am', 'instrument', '-w', '-e', 'livePipe', 'true', 'cn.czzu.mica.dev.test/cn.czzu.mica.MicaInstrumentation'], {
      windowsHide: true, stdio: ['ignore', 'pipe', 'ignore'], timeout: 440000,
    });
    const writer = spawn('adb', [...asApp, 'timeout', '45', 'dd', `of=${pipe}`, 'conv=notrunc', 'status=none'], {
      windowsHide: true, stdio: ['pipe', 'ignore', 'ignore'], timeout: 55000,
    });
    writer.stdin.on('error', () => {});
    writer.stdin.end(JSON.stringify({url,password}) + '\n');
    let ok = false;
    const reported = new Set();
    const lines = require('node:readline').createInterface({ input: child.stdout });
    lines.on('line', line => {
      if (/^(LIVE_|MICA_DEVICE_LIVE_PROXY_|SNAPSHOT_OK)/.test(line) && !reported.has(line)) console.log(line.split(' at=')[0]);
      reported.add(line);
      if (line === 'MICA_DEVICE_LIVE_PROXY_OK') ok = true;
    });
    const statuses = await Promise.all([writer, child].map(p => new Promise(resolve => {
      p.once('close', resolve);
      p.once('error', () => resolve(1));
    })));
    if (!ok || statuses.some(code => code !== 0)) process.exitCode = 1;
  } finally {
    try { adb('rm', '-f', pipe); } catch { process.exitCode = 1; }
  }
}

async function run() {
  const root = path.resolve(__dirname, '..');
  const env = { ...process.env };
  delete env.ELECTRON_RUN_AS_NODE;
  delete env.NODE_OPTIONS;
  env.MICA_TEST_SUBSCRIPTION = (await hidden('HTTPS URL')).trim();
  env.MICA_TEST_SUBSCRIPTION_PASSWORD = await hidden('Password or AGE identity (optional)');
  if (process.argv[2] === '--android') return androidCheck(process.argv[3], env.MICA_TEST_SUBSCRIPTION, env.MICA_TEST_SUBSCRIPTION_PASSWORD);
  const child = spawn(path.join(root, 'node_modules/electron/dist/electron.exe'), [root, '--live-proxy-test'], {
    cwd: root, env, windowsHide: true, stdio: ['ignore', 'pipe', 'ignore'],
  });
  delete env.MICA_TEST_SUBSCRIPTION;
  delete env.MICA_TEST_SUBSCRIPTION_PASSWORD;
  const lines = require('node:readline').createInterface({ input: child.stdout });
  let verified = false;
  lines.on('line', line => {
    if (/^MICA_PRIVATE_LIVE_(RESULT|FAILED) /.test(line)) {
      console.log(line);
      if (line.startsWith('MICA_PRIVATE_LIVE_RESULT ')) verified = true;
    }
  });
  child.on('error', () => { process.exitCode = 1; });
  child.once('close', code => { process.exitCode = verified ? code ?? 1 : 1; });
}
run().catch(() => { console.error('Private test could not start. Verify the device, debug packages and test environment.'); process.exitCode = 1; });
