const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const read = file => fs.readFileSync(path.resolve(__dirname, '..', file), 'utf8');
const proxy = read('android/app/src/main/java/cn/czzu/mica/MicaProxy.java');
const diagnostics = read('android/app/src/main/java/cn/czzu/mica/ProxyDiagnostics.java');
const harness = read('android/app/src/androidTest/java/cn/czzu/mica/AndroidUxAcceptance.java');

test('Android proxy diagnostics are in-memory fixed codes and never enter the page or bridge snapshot', () => {
  assert.match(diagnostics, /Map\.of\("phase", current\.get\("phase"\), "code", ActionErrors\.classify\(error\)\.name\(\), "kind", kind\(error\), "coreExit", current\.get\("coreExit"\)\)/);
  assert.doesNotMatch(diagnostics, /getMessage|getClass|printStackTrace|(?:error|failure|exception)\.toString\(|\b(?:File|Log|Context|SharedPreferences)\b/);
  const snapshot = proxy.slice(proxy.indexOf('Map<String, Object> snapshot()'), proxy.indexOf('private boolean nodeMatches('));
  assert.doesNotMatch(snapshot, /diagnostics/);
  assert.ok(proxy.indexOf('diagnostics.failure(failure);') < proxy.indexOf('proxyLost(protectedCancellation'));
  for (const phase of ['ISOLATE', 'RESOLVE_NODE', 'WRITE_CONFIG', 'SPAWN_CORE', 'WAIT_CONTROLLER', 'CONFIRM_WEBVIEW', 'SAVE_RESUME', 'READY'])
    assert.ok(proxy.includes(`diagnostics.enter(ProxyDiagnostics.Phase.${phase})`), phase);
  assert.match(proxy, /Do not persist secrets or core output/);
  assert.match(proxy, /if \(alive\) diagnostics\.enter\(ProxyDiagnostics\.Phase\.CONTROLLER_TIMEOUT\);\s*else diagnostics\.coreExited\(spawned\.exitValue\(\)\)/);
});

test('Android route failure evidence is allowlisted and does not weaken the exact route assertion', () => {
  const report = harness.slice(harness.indexOf('private JsonObject report('), harness.indexOf('private File resumeFile()'));
  assert.match(report, /List\.of\("blocked","proxy","system","dnsOnly","failed"\)\.contains\(route\)/);
  assert.match(report, /MICA_PROXY_ROUTE/);
  assert.match(report, /\(\(ProxyDiagnostics\)field\(proxy,"diagnostics"\)\)\.snapshot\(\)/);
  assert.match(report, /require\(expected\.equals\(out\.get\(key\)\.getAsString\(\)\),"route "\+key\+" is "\+expected\)/);
  assert.doesNotMatch(report, /getMessage|\.get\("(?:status|node|profileId|url|secret)"\)|toJson\(out\)/);
  assert.ok(report.indexOf('test.sendStatus(0,message)') < report.indexOf('require(expected.equals('));
  const cancel = harness.slice(harness.indexOf('if(stage.equals("readiness-cancel")) {', harness.indexOf('setField(proxy,"controller",fixture);gate.countDown();')),
    harness.indexOf('} else if(stage.equals("readiness-off"))'));
  assert.match(cancel, /mica\.invoke\('cancelProxyConnection',\{\}\)/);
  assert.doesNotMatch(cancel, /mica\.invoke\('disconnectProxy'/);
  assert.match(cancel, /report\("blocked"\)/);
});

test('Android startup only treats a missing local proxy group as pending and keeps all route commit guards', () => {
  const ready = proxy.slice(proxy.indexOf('private boolean nodeReady('), proxy.indexOf('static Profile parse('));
  assert.match(ready, /if \(response\.code\(\) == 404\) return false;\s*throw new ActionErrors\.Failure\(ActionErrors\.Code\.NETWORK_FAILED/);
  assert.match(ready, /SafeHttp\.limited\(response\.body\(\)\.byteStream\(\), 256 \* 1024\)/);
  assert.match(ready, /return expected\.equals\(value\.getAsString\(\)\)/);
  const startup = proxy.slice(proxy.indexOf('private void startProxy('), proxy.indexOf('private void stopRuntime()'));
  assert.match(startup, /TimeUnit\.SECONDS\.toNanos\(12\)/);
  assert.match(startup, /while \(!closed && generation == connectionGeneration && System\.nanoTime\(\) < deadline && spawned\.isAlive\(\)\)/);
  assert.match(startup, /catch \(java\.net\.ConnectException starting\)/);
  assert.match(startup, /if \(!ready\)\s*\{/);
  assert.ok(startup.indexOf('if (!ready)') < startup.indexOf('applyWebViewProxy(mixedPort)'));
  assert.ok(startup.indexOf('applyWebViewProxy(mixedPort)') < startup.indexOf('resume.connected(profile.id, selected)'));
  assert.ok(startup.indexOf('resume.connected(profile.id, selected)') < startup.indexOf('guard.connected()'));
});
