const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const { videoAction, videoControl, sleepTab } = require("../desktop/playback.cjs");

const videoSource = fs.readFileSync(path.join(__dirname, "../shared/video.js"), "utf8");

function fakeVideo({
  duration = 120,
  currentTime = 10,
  playing = true,
  videoWidth = 1280,
  videoHeight = 720,
  seekable = [[0, 120]],
  error = null,
  readyState = 4,
  srcObject = null,
  disablePictureInPicture = false,
  requestFullscreen = () => Promise.resolve(),
  requestPictureInPicture = () => Promise.resolve(),
} = {}) {
  return {
    duration,
    currentTime,
    paused: !playing,
    ended: false,
    videoWidth,
    videoHeight,
    error,
    readyState,
    srcObject,
    disablePictureInPicture,
    requestFullscreen,
    requestPictureInPicture,
    seekable: {
      length: seekable.length,
      start: (i) => seekable[i][0],
      end: (i) => seekable[i][1],
    },
  };
}

function runVideo(videos, options, { fullscreenElement = null, fullscreenEnabled = true, pictureInPictureEnabled = true } = {}) {
  const document = {
    querySelectorAll: () => videos,
    fullscreenElement,
    fullscreenEnabled,
    pictureInPictureEnabled,
  };
  const context = vm.createContext({ document });
  const fn = vm.runInContext(`(${videoSource})`, context, { filename: "shared/video.js" });
  return fn(options);
}

test("video script picks the active visible video and samples bounded playback state", () => {
  const broken = fakeVideo({ playing: true, error: { code: 3 } });
  const unready = fakeVideo({ playing: true, readyState: 0 });
  const audioOnly = fakeVideo({ playing: true, videoWidth: 0, videoHeight: 0 });
  const camera = fakeVideo({ playing: true, srcObject: {} });
  const largePaused = fakeVideo({ playing: false, videoWidth: 3840, videoHeight: 2160, currentTime: 3, duration: 300 });
  const playingSmall = fakeVideo({ playing: true, videoWidth: 640, videoHeight: 360, currentTime: 7, duration: 60 });
  const sampled = runVideo([broken, unready, audioOnly, camera, largePaused, playingSmall], { command: "sample" });
  assert.deepEqual({ ...sampled }, { position: 7, duration: 60, playing: true });
  assert.deepEqual({ ...runVideo([largePaused], { command: "sample" }) }, { position: 3, duration: 300, playing: false });
  assert.equal(runVideo([broken, unready, audioOnly, camera], { command: "sample" }), null);
  assert.equal(runVideo([], { command: "sample" }), null);
  for (const duration of [0, 0.5, 604801, NaN, Infinity]) {
    assert.equal(runVideo([fakeVideo({ duration })], { command: "sample" }), null, String(duration));
  }
  assert.equal(runVideo([fakeVideo({ currentTime: NaN })], { command: "sample" }), null);
});

test("fullscreen and picture-in-picture report gesture success or refusal without throwing", async () => {
  let calls = 0;
  const video = fakeVideo({
    requestFullscreen() { calls += 1; return Promise.resolve(); },
    requestPictureInPicture() { calls += 10; return Promise.resolve(); },
  });
  assert.equal(await runVideo([video], { command: "fullscreen" }), true);
  assert.equal(await runVideo([video], { command: "pip" }), true);
  assert.equal(calls, 11);
  assert.equal(
    await runVideo([video], { command: "fullscreen" }, { fullscreenElement: { contains: () => true } }),
    true,
  );
  assert.equal(
    await runVideo([video], { command: "fullscreen" }, { fullscreenEnabled: false }),
    false,
  );
  assert.equal(
    await runVideo([fakeVideo({ requestFullscreen: () => Promise.reject(new Error("denied")) })], { command: "fullscreen" }),
    false,
  );
  assert.equal(
    await runVideo([video], { command: "pip" }, { pictureInPictureEnabled: false }),
    false,
  );
  assert.equal(await runVideo([fakeVideo({ disablePictureInPicture: true })], { command: "pip" }), false);
  assert.equal(
    await runVideo([fakeVideo({ requestPictureInPicture: () => Promise.reject(new Error("denied")) })], { command: "pip" }),
    false,
  );
  assert.equal(await runVideo([], { command: "fullscreen" }), null);
});

test("seek and skip stay inside the known duration and seekable ranges", () => {
  const video = fakeVideo({ duration: 100, currentTime: 50, seekable: [[0, 40], [45, 100]] });
  const seek = runVideo([video], { command: "seek", seconds: 30, duration: 100 });
  assert.equal(video.currentTime, 30);
  assert.deepEqual({ ...seek }, { position: 30, duration: 100, playing: true });
  assert.equal(runVideo([video], { command: "seek", seconds: 42, duration: 100 }), null);
  assert.equal(runVideo([video], { command: "seek", seconds: 100, duration: 100 }), null);
  assert.equal(runVideo([video], { command: "seek", seconds: -1, duration: 100 }), null);
  assert.equal(runVideo([video], { command: "seek", seconds: 30, duration: 98 }), null);
  assert.equal(runVideo([video], { command: "seek", seconds: 30 }), null);
  assert.equal(video.currentTime, 30);
  video.currentTime = 95;
  const forward = runVideo([video], { command: "skip", seconds: 10 });
  assert.equal(video.currentTime, 99.9);
  assert.ok(Math.abs(forward.position - 99.9) < 1e-9);
  video.currentTime = 2;
  const back = runVideo([video], { command: "skip", seconds: -10 });
  assert.equal(video.currentTime, 0);
  assert.equal(back.position, 0);
  assert.equal(runVideo([video], { command: "skip", seconds: 5 }), null);
  assert.equal(runVideo([video], { command: "skip", seconds: -10.5 }), null);
  assert.equal(runVideo([video], { command: "skip", seconds: 10.0001 }), null);
  assert.equal(runVideo([video], { command: "pause" }), null);
});

test("desktop video actions validate commands and durations", () => {
  assert.deepEqual(videoAction({ command: "sample" }), { command: "sample" });
  assert.deepEqual(videoAction({ command: "pip" }), { command: "pip" });
  assert.deepEqual(videoAction({ command: "fullscreen" }), { command: "fullscreen" });
  assert.deepEqual(videoAction({ command: "seek", seconds: 12, duration: 120 }), {
    command: "seek",
    seconds: 12,
    duration: 120,
  });
  for (const bad of [
    { command: "skip", seconds: 10 },
    { command: "seek", seconds: 120, duration: 120 },
    { command: "seek", seconds: -1, duration: 120 },
    { command: "seek", seconds: 12, duration: 0 },
    { command: "seek", seconds: 12, duration: 604801 },
    { command: "seek", seconds: NaN, duration: 120 },
    { command: "seek", seconds: 12, duration: Infinity },
    { command: "seek", seconds: "12", duration: 120 },
    { command: "exec" },
    {},
  ])
    assert.throws(() => videoAction(bad), /无效的视频操作/, JSON.stringify(bad));
});

function fakeWc(result, { throws = null, onExecute = null } = {}) {
  const calls = [];
  return {
    calls,
    async executeJavaScriptInIsolatedWorld(worldId, scripts, gesture) {
      calls.push({ worldId, code: scripts[0].code, gesture });
      if (onExecute) onExecute();
      if (throws) throw throws;
      return typeof result === "function" ? result() : result;
    },
  };
}

test("desktop video control injects into the isolated world and validates page results", async () => {
  const wc = fakeWc({ position: 10, duration: 100, playing: true });
  const current = () => true;
  assert.deepEqual(await videoControl(wc, { command: "sample" }, current), {
    position: 10,
    duration: 100,
    playing: true,
  });
  assert.equal(wc.calls[0].worldId, 614);
  assert.equal(wc.calls[0].gesture, false);
  assert.ok(wc.calls[0].code.includes('{"command":"sample"}'));

  await videoControl(wc, { command: "seek", seconds: 12, duration: 100 }, current);
  assert.equal(wc.calls[1].gesture, false);
  assert.ok(wc.calls[1].code.includes('{"command":"seek","seconds":12,"duration":100}'));

  for (const bad of [
    null,
    { position: 1, duration: 100, playing: "yes" },
    { position: NaN, duration: 100, playing: true },
    { position: 1, duration: 0, playing: true },
    { position: 1, duration: 604801, playing: true },
    { position: -1, duration: 100, playing: true },
    { position: 101, duration: 100, playing: true },
  ]) {
    assert.equal(await videoControl(fakeWc(bad), { command: "sample" }, current), null, JSON.stringify(bad));
  }
  assert.equal(await videoControl(fakeWc({ position: 1, duration: 10, playing: true }), { command: "sample" }, () => false), null);
  assert.equal(await videoControl(fakeWc(null, { throws: new Error("gone") }), { command: "sample" }, current), null);
  assert.equal(await videoControl(fakeWc(null, { throws: new Error("gone") }), { command: "pip" }, current).catch((e) => e.message), "播放器未允许此操作，请使用网页播放器按钮");
});

test("desktop video gestures require an explicit page confirmation", async () => {
  for (const command of ["fullscreen", "pip"]) {
    const wc = fakeWc(true);
    assert.equal(await videoControl(wc, { command }, () => true), true);
    assert.equal(wc.calls[0].worldId, 614);
    assert.equal(wc.calls[0].gesture, true);
    assert.equal(await videoControl(fakeWc(false), { command }, () => true).catch((e) => e.message), "未找到可用视频，或此网页不支持该操作");
    assert.equal(await videoControl(fakeWc(1), { command }, () => true).catch((e) => e.message), "未找到可用视频，或此网页不支持该操作");
    assert.equal(await videoControl(fakeWc(true), { command }, () => false), null);
  }
});

function sleepFixture(overrides = {}) {
  const wc = {
    destroyed: false,
    url: "https://news.example/",
    loading: false,
    devtools: false,
    audible: false,
    guardResult: true,
    calls: [],
    isDestroyed() { return this.destroyed; },
    getURL() { return this.url; },
    isLoadingMainFrame() { return this.loading; },
    isDevToolsOpened() { return this.devtools; },
    isCurrentlyAudible() { return this.audible; },
    async executeJavaScriptInIsolatedWorld(world, scripts) {
      this.calls.push({ world, code: scripts[0].code });
      return typeof this.guardResult === "function" ? this.guardResult() : this.guardResult;
    },
  };
  const tab = {
    id: "t1",
    view: { webContents: wc },
    isPrivate: false,
    pinned: false,
    loading: false,
    error: false,
    restored: false,
    documentRevision: 4,
    url: "https://news.example/",
    visible: true,
    ...overrides,
  };
  const active = { id: "t2", isPrivate: false };
  return {
    tab,
    wc,
    active,
    payload: { tabId: "t2", documentRevision: 4, expectedUrl: "https://news.example/" },
  };
}

test("sleeping a background tab guards its document and disposes only the view", async () => {
  const { tab, wc, active, payload } = sleepFixture();
  const disposed = [];
  await sleepTab(tab, payload, () => active, (value) => disposed.push(value));
  assert.deepEqual(disposed, [tab]);
  assert.equal(tab.view, null);
  assert.equal(tab.restored, true);
  assert.equal(tab.visible, false);
  assert.equal(wc.calls.length, 1);
  assert.equal(wc.calls[0].world, 615);
  assert.match(wc.calls[0].code, /pictureInPictureElement/);
  assert.match(wc.calls[0].code, /fullscreenElement/);
  assert.match(wc.calls[0].code, /every\(v=>v\.paused \|\| v\.ended\)/);
});

test("sleep refuses active, private, pinned, loading, stale and audible pages", async () => {
  const cases = [
    ["active-other", (f) => { f.active.id = "other"; }],
    ["active-null", (f) => { f.active = null; }],
    ["active-self", (f) => { f.active = f.tab; f.tab.id = "t2"; }], // the active tab itself
    ["active-private", (f) => { f.active.isPrivate = true; }],
    ["private", (f) => { f.tab.isPrivate = true; }],
    ["pinned", (f) => { f.tab.pinned = true; }],
    ["loading", (f) => { f.tab.loading = true; }],
    ["error", (f) => { f.tab.error = true; }],
    ["already-restored", (f) => { f.tab.restored = true; }],
    ["revision", (f) => { f.tab.documentRevision = 5; }],
    ["url", (f) => { f.tab.url = "https://other.example/"; }],
    ["home", (f) => { f.tab.url = "mica://newtab"; f.wc.url = "mica://newtab"; }],
    ["wc-url", (f) => { f.wc.url = "https://other.example/"; }],
    ["wc-loading", (f) => { f.wc.loading = true; }],
    ["devtools", (f) => { f.wc.devtools = true; }],
    ["audible", (f) => { f.wc.audible = true; }],
    ["destroyed", (f) => { f.wc.destroyed = true; }],
    ["guard-false", (f) => { f.wc.guardResult = false; }],
    ["no-view", (f) => { f.tab.view = null; }],
  ];
  for (const [name, mutate] of cases) {
    const fixture = sleepFixture();
    mutate(fixture);
    const disposed = [];
    await assert.rejects(
      sleepTab(fixture.tab, fixture.payload, () => fixture.active, (value) => disposed.push(value)),
      /该页正在使用、含表单或无法安全休眠/,
      name,
    );
    assert.deepEqual(disposed, [], name);
    if (fixture.tab.view) {
      assert.equal(fixture.tab.restored, name === "already-restored", name);
      assert.equal(fixture.tab.visible, true, name);
    }
  }
  await assert.rejects(sleepTab(null, { tabId: "t2", documentRevision: 4, expectedUrl: "https://news.example/" }, () => ({ id: "t2" }), () => {}), /无法安全休眠/);
});

test("sleep re-checks the page after the guard and never disposes a changed tab", async () => {
  const first = sleepFixture();
  first.wc.guardResult = () => {
    first.wc.url = "https://changed.example/";
    return true;
  };
  const disposed = [];
  await assert.rejects(
    sleepTab(first.tab, first.payload, () => first.active, (value) => disposed.push(value)),
    /无法安全休眠/,
  );
  assert.deepEqual(disposed, []);
  assert.ok(first.tab.view);

  const second = sleepFixture();
  second.wc.guardResult = () => {
    second.active.id = "switched";
    return true;
  };
  await assert.rejects(
    sleepTab(second.tab, second.payload, () => second.active, (value) => disposed.push(value)),
    /无法安全休眠/,
  );
  assert.deepEqual(disposed, []);
  assert.ok(second.tab.view);

  const third = sleepFixture();
  third.wc.guardResult = () => { throw new Error("页面已销毁"); };
  await assert.rejects(
    sleepTab(third.tab, third.payload, () => third.active, (value) => disposed.push(value)),
    /页面已销毁/,
  );
  assert.deepEqual(disposed, []);
  assert.ok(third.tab.view);
});
