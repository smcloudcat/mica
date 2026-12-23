const test = require("node:test");
const assert = require("node:assert/strict");
const { parseSession, serializeSession, SESSION_SCHEMA_VERSION } = require("../shared/session.cjs");

const ID1 = "11111111-1111-4111-8111-111111111111";
const ID2 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const ID3 = "bbbbbbbb-bbbb-4bbb-abbb-bbbbbbbbbbbb";
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const empty = () => ({ schemaVersion: 2, activeId: "", tabs: [] });
const tab = (id = ID1, url = "https://example.com/", title = "Example") => ({ id, url, title });
const session = (tabs = [tab()], activeId = ID1) => ({ schemaVersion: 2, activeId, tabs });
const numberedTabs = (count) => Array.from({ length: count }, (_, index) =>
  tab(`${index.toString(16).padStart(8, "0")}-0000-4000-8000-000000000000`, `https://example.com/${index}`, `${index}`));

function assertValidIds(tabs) {
  assert.equal(new Set(tabs.map(({ id }) => id)).size, tabs.length);
  for (const { id } of tabs) assert.match(id, UUID_V4);
}

test("schema version and empty/unsupported session results are explicit", () => {
  assert.equal(SESSION_SCHEMA_VERSION, 2);
  for (const value of [undefined, null, true, false, 0, 2, "[]", "{}", {},
    { schemaVersion: 1, tabs: [tab()] }, { schemaVersion: "2", tabs: [tab()] },
    { schemaVersion: 3, tabs: [tab()] }, { tabs: [tab()] },
    { schemaVersion: 2 }, { schemaVersion: 2, tabs: {} },
    { schemaVersion: 2, tabs: "[]" }, { schemaVersion: 2, tabs: null }]) {
    assert.deepEqual(parseSession(value), empty());
  }
  assert.deepEqual(parseSession([]), empty());
  assert.deepEqual(parseSession(session([])), empty());
  const first = parseSession(null), second = parseSession(null);
  assert.notEqual(first, second);
  assert.notEqual(first.tabs, second.tabs);
});

test("legacy arrays migrate in order with fresh UUIDv4 IDs and retain duplicate URLs", () => {
  const legacy = [
    { url: "https://example.com/one", title: "First" },
    { url: "https://example.com/one", title: "Same URL, separate tab" },
    { url: "http://localhost:8080/two", title: "Local" },
  ];
  const parsed = parseSession(legacy);
  assert.equal(parsed.schemaVersion, 2);
  assert.deepEqual(parsed.tabs.map(({ url, title }) => ({ url, title })), legacy);
  assertValidIds(parsed.tabs);
  assert.equal(parsed.activeId, parsed.tabs[0].id);
  assert.equal(parsed.tabs.some(({ url }) => url === "mica://newtab"), false);
  assert.notEqual(parseSession(legacy).tabs[0].id, parsed.tabs[0].id);
  assert.deepEqual(legacy.map(Object.keys), Array(3).fill(["url", "title"]));
});

test("legacy migration does not invent lost home, IDs or active state", () => {
  const legacy = [
    { id: ID2, active: true, url: "mica://newtab", title: "Not in old persisted format" },
    { id: ID2, url: "https://example.com/", title: "Saved" },
    { url: "https://example.com/second", title: "Other", active: true },
  ];
  legacy.activeId = ID2;
  const parsed = parseSession(legacy);
  assert.deepEqual(parsed.tabs.map(({ title }) => title), ["Saved", "Other"]);
  assertValidIds(parsed.tabs);
  assert.notEqual(parsed.tabs[0].id, ID2);
  assert.equal(parsed.activeId, parsed.tabs[0].id);
});

test("legacy to v2 JSON roundtrip retains newly assigned IDs, order and chosen active tab", () => {
  const migrated = parseSession([
    { url: "https://example.com/", title: "One" },
    { url: "https://example.com/", title: "Two" },
  ]);
  const saved = serializeSession(migrated.tabs, migrated.tabs[1].id);
  assert.equal(saved.activeId, migrated.tabs[1].id);
  assert.deepEqual(parseSession(JSON.parse(JSON.stringify(saved))), saved);
  assert.deepEqual(parseSession(saved).tabs, migrated.tabs);
});

test("v2 roundtrip preserves home tabs and active identity with lowercase stable UUIDs", () => {
  const input = session([
    tab(ID2.toUpperCase(), "mica://newtab", "新标签页"),
    tab(ID1, "https://example.com/", "Example"),
    tab(ID3, "mica://newtab", "Another home"),
  ], ID2.toUpperCase());
  const expected = session([
    tab(ID2, "mica://newtab", "新标签页"), tab(), tab(ID3, "mica://newtab", "Another home"),
  ], ID2);
  assert.deepEqual(parseSession(input), expected);
  assert.deepEqual(serializeSession(input.tabs, input.activeId), expected);
  assert.deepEqual(parseSession(JSON.parse(JSON.stringify(expected))), expected);
  assert.equal(parseSession(session(expected.tabs, ID3)).activeId, ID3);
});

test('v2 preserves only explicit ordinary pins, stably partitions them, and retains the active id', () => {
  const a = { ...tab(), pinned: 'true' };
  const b = { ...tab(ID2), pinned: true };
  const c = { ...tab(ID3), pinned: true };
  const input = [a, b, c];
  const result = serializeSession(input, ID1);
  assert.deepEqual(result, session([b, c, tab()], ID1));
  assert.deepEqual(parseSession(result), result);
  assert.deepEqual(parseSession(session([a, {...b, isPrivate:true}, c])).tabs, [c,tab()]);
  assert.equal(parseSession([b]).tabs[0].pinned, undefined);
  assert.deepEqual(input.map(t => t.id), [ID1,ID2,ID3]);
  Object.defineProperty(a, 'pinned', { get() { throw Error('getter invoked'); } });
  assert.deepEqual(serializeSession([a],ID1).tabs,[tab()]);
});

test("v2 does not collapse tabs sharing a URL or repeated home pages", () => {
  const tabs = [tab(), tab(ID2), tab(ID3, "mica://newtab", "Home")];
  assert.deepEqual(parseSession(session(tabs, ID2)), session(tabs, ID2));
  assert.equal(serializeSession(tabs, ID2).tabs.length, 3);
});

test("active IDs must reference retained tabs and otherwise fall back to the first valid tab", () => {
  for (const activeId of [undefined, null, {}, 0, "missing", ID3]) {
    assert.equal(parseSession(session([tab(), tab(ID2)], activeId)).activeId, ID1);
  }
  assert.equal(parseSession(session([
    tab(ID3, "file:///private", "Rejected"), tab(ID2), tab(),
  ], ID3)).activeId, ID2);
  assert.equal(parseSession(session([tab(ID3, "file:///private")], ID3)).activeId, "");
  assert.equal(serializeSession([tab(), tab(ID2)], ID2.toUpperCase()).activeId, ID2);
});

test("v2 rejects missing, non-string, non-v4 and malformed IDs rather than generating unstable replacements", () => {
  for (const id of [undefined, null, 123, {}, "", "../../tab", ID1 + "\n", " " + ID1,
    ID1.replace("-4111-", "-1111-"), ID1.replace("-8111-", "-7111-"),
    "00000000-0000-0000-0000-000000000000"]) {
    assert.deepEqual(parseSession(session([{ ...tab(), id }], id)), empty());
  }
  const missing = { url: "https://example.com/", title: "Missing ID" };
  assert.deepEqual(parseSession(session([missing])), empty());
});

test("duplicate IDs are skipped after the first valid occurrence so active selection is unambiguous", () => {
  const first = tab(ID2, "https://example.com/first", "First");
  const next = tab(ID2.toUpperCase(), "https://example.com/second", "Duplicate ID");
  const last = tab(ID1, "https://example.com/first", "Duplicate URL, different ID");
  const expected = session([first, last], ID2);
  assert.deepEqual(parseSession(session([first, next, last], ID2.toUpperCase())), expected);
  assert.deepEqual(serializeSession([first, next, last], ID2), expected);
  assert.deepEqual(parseSession(session([tab(ID2, "file:///bad"), first], ID2)), session([first], ID2));
});

test("records require their own typed id/url/title data fields without coercion or inherited fields", () => {
  let coercions = 0;
  const nonString = { toString() { coercions++; return "https://example.com/"; } };
  const arrayTab = [];
  Object.assign(arrayTab, tab());
  const badRecords = [null, undefined, false, 1, "https://example.com/", [], arrayTab,
    Object.create(tab()), { ...tab(), url: nonString }, { ...tab(), title: nonString },
    { ...tab(), id: nonString }, { id: ID1, url: "https://example.com/" },
    { id: ID1, title: "No URL" }, { ...tab(), title: 0 }, { ...tab(), title: null }];
  for (const bad of badRecords) assert.deepEqual(parseSession(session([bad])), empty());
  assert.equal(coercions, 0);
  const nullPrototype = Object.assign(Object.create(null), tab());
  assert.deepEqual(parseSession(session([nullPrototype])), session());
  assert.deepEqual(parseSession([{ url: "https://example.com/" }, { url: nonString, title: "Bad" }]), empty());
});

test("session URLs reject special schemes, credentials, malformed addresses and control characters", () => {
  const denied = ["", "example.com", "/relative", "http://", "https://[invalid]/", "https://example.com:70000/",
    "file:///C:/private", "data:text/html,hello", "javascript:alert(1)", "about:blank", "blob:https://example.com/id",
    "ftp://example.com/", "devtools://devtools/", "mica://other", "mica://newtab/", "MICA://newtab",
    "https://user@example.com/", "https://user:password@example.com/", "http://:password@localhost/",
    "https://example.com/\u0000", "https://example.com/\nnext", "https://example.com/\tpath",
    "\rhttps://example.com/", "https://example.com/\u007f", "https://example.com/\u0085"];
  for (const url of denied) {
    assert.deepEqual(parseSession(session([tab(ID1, url)])), empty(), url);
    assert.deepEqual(serializeSession([tab(ID1, url)], ID1), empty(), url);
    assert.deepEqual(parseSession([{ url, title: "Bad" }]), empty(), url);
  }
});

test("app asset host and all subdomains are denied after URL canonicalization, including trailing dots", () => {
  for (const host of ["appassets.androidplatform.net", "APPASSETS.ANDROIDPLATFORM.NET", "a.appassets.androidplatform.net",
    "deep.sub.appassets.androidplatform.net", "appassets.androidplatform.net.", "a.appassets.androidplatform.net..",
    "%61ppassets.androidplatform.net"]) {
    for (const scheme of ["http", "https"]) {
      const url = `${scheme}://${host}/assets/index.html`;
      assert.deepEqual(parseSession(session([tab(ID1, url)])), empty(), url);
      assert.deepEqual(parseSession([{ url, title: "Assets" }]), empty(), url);
    }
  }
  for (const url of ["https://notappassets.androidplatform.net/", "https://appassets.androidplatform.net.example/",
    "https://example.com/appassets.androidplatform.net"]) {
    assert.equal(parseSession(session([tab(ID1, url)])).tabs[0].url, url);
  }
});

test("ordinary HTTP(S) browsing policy retains loopback, private hosts, ports and valid canonical URLs", () => {
  for (const url of ["http://localhost:8080/", "http://127.0.0.1/", "http://10.0.0.1/private",
    "https://192.168.1.2:8443/admin", "http://172.16.0.1/", "http://[::1]:8080/", "http://[fc00::1]/",
    "http://server.internal/", "http://printer.local/", "https://example.com/path?q=1#fragment",
    "HTTPS://EXAMPLE.COM:443/path", "https://例子.com/页面", "http://2130706433/"]) {
    const expected = new URL(url).href;
    assert.equal(parseSession(session([tab(ID1, url)])).tabs[0].url, expected, url);
    assert.equal(parseSession([{ url, title: "Legacy" }]).tabs[0].url, expected, url);
  }
});

test("URL length is bounded at 8192 before and after canonicalization", () => {
  const prefix = "https://example.com/";
  const exact = prefix + "a".repeat(8192 - prefix.length);
  assert.equal(parseSession(session([tab(ID1, exact)])).tabs[0].url, exact);
  for (const url of [exact + "a", prefix + "中".repeat(1000), " ".repeat(8192) + prefix]) {
    assert.deepEqual(parseSession(session([tab(ID1, url)])), empty());
    assert.deepEqual(parseSession([{ url, title: "Long" }]), empty());
  }
});

test("titles are capped at 160 without fetching or coercion, and output drops transient runtime fields", () => {
  const long = "中".repeat(161);
  const record = Object.freeze({ ...tab(ID1, "https://example.com/", long), view: {}, loading: true, visible: true, error: "old" });
  const tabs = Object.freeze([record, Object.freeze(tab(ID2, "mica://newtab", ""))]);
  const parsed = serializeSession(tabs, ID2);
  assert.equal(parsed.tabs[0].title, "中".repeat(160));
  assert.equal(record.title.length, 161);
  assert.equal(parsed.tabs[1].title, "");
  assert.deepEqual(Object.keys(parsed), ["schemaVersion", "activeId", "tabs"]);
  for (const value of parsed.tabs) assert.deepEqual(Object.keys(value), ["id", "url", "title"]);
  parsed.tabs[0].title = "changed";
  assert.equal(record.title, long);
  assert.equal(parseSession([{ url: "https://example.com/", title: long }]).tabs[0].title.length, 160);
});

test("the first 40 valid tabs are retained and callers may lower but not raise that cap", () => {
  const tabs = numberedTabs(45);
  const value = session([tab(ID1, "file:///bad"), ...tabs], tabs[42].id);
  const parsed = parseSession(value);
  assert.deepEqual(parsed.tabs, tabs.slice(0, 40));
  assert.equal(parsed.activeId, tabs[0].id);
  assert.deepEqual(serializeSession(tabs, tabs[39].id), session(tabs.slice(0, 40), tabs[39].id));
  assert.deepEqual(parseSession(value, { maxTabs: 20 }), session(tabs.slice(0, 20), tabs[0].id));
  assert.deepEqual(parseSession(value, { maxTabs: 1 }), session(tabs.slice(0, 1), tabs[0].id));
  assert.deepEqual(parseSession(value, { maxTabs: 0 }), empty());
  for (const maxTabs of [41, 1000, -1, 1.5, "20", null, NaN, Infinity]) {
    assert.equal(parseSession(value, { maxTabs }).tabs.length, 40);
  }
  const legacy = tabs.map(({ url, title }) => ({ url, title }));
  assert.equal(parseSession(legacy).tabs.length, 40);
  assert.equal(parseSession(legacy, { maxTabs: 20 }).tabs.length, 20);
  assert.equal(parseSession(legacy, { maxTabs: 0 }).tabs.length, 0);
});

test("serializeSession rejects non-array collections and returns an object rather than JSON text", () => {
  for (const tabs of [undefined, null, {}, "[]", true, { 0: tab(), length: 1 }]) {
    assert.deepEqual(serializeSession(tabs, ID1), empty());
  }
  assert.deepEqual(serializeSession([], ID1), empty());
  assert.deepEqual(serializeSession([tab()], ID1), session());
});

test("parsing and serialization never invoke own accessors, inherited getters or toJSON hooks", () => {
  let calls = 0;
  const getter = () => { calls++; throw new Error("Getter must not run"); };
  for (const field of ["schemaVersion", "tabs", "activeId"]) {
    const input = session();
    Object.defineProperty(input, field, { get: getter });
    assert.doesNotThrow(() => parseSession(input));
  }
  for (const field of ["id", "url", "title"]) {
    const input = tab();
    Object.defineProperty(input, field, { get: getter });
    assert.deepEqual(serializeSession([input], ID1), empty());
    assert.deepEqual(parseSession(session([input])), empty());
    if (field !== "id") assert.deepEqual(parseSession([input]), empty());
  }
  const runtime = tab();
  for (const field of ["view", "loading", "unrelated", "toJSON"]) {
    Object.defineProperty(runtime, field, { get: getter });
  }
  assert.deepEqual(serializeSession([runtime], ID1), session());
  const inherited = Object.create(Object.defineProperties({}, {
    id: { get: getter }, url: { get: getter }, title: { get: getter },
  }));
  assert.deepEqual(serializeSession([inherited], ID1), empty());
  const records = [tab()];
  Object.defineProperty(records, 0, { get: getter });
  assert.deepEqual(serializeSession(records, ID1), empty());
  const inheritedRecords = new Array(1);
  Object.setPrototypeOf(inheritedRecords, Object.defineProperty(Object.create(Array.prototype), "0", { get: getter }));
  assert.deepEqual(serializeSession(inheritedRecords, ID1), empty());
  assert.equal(calls, 0);
});
