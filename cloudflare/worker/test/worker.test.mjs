// Run: node --test cloudflare/worker/test/   (Node 20+)
import test from "node:test";
import assert from "node:assert/strict";
if (!crypto.subtle.timingSafeEqual) {
  // Workers-only API; equivalent for tests.
  crypto.subtle.timingSafeEqual = (a, b) => { a = new Uint8Array(a); b = new Uint8Array(b); if (a.length !== b.length) return false; let r = 0; for (let i = 0; i < a.length; i++) r |= a[i] ^ b[i]; return r === 0; };
}
const W = await import("../worker.js");
const worker = W.default;
const ENV = { GROQ_API_KEY: "g", JARVIS_API_TOKEN: "legacy-token-123", JARVIS_PAIRING_CODE: "pair-code-9876", JARVIS_SIGNING_KEY: "k".repeat(40) };
let aiReply = null, aiCalls = [];
globalThis.fetch = async (url, init) => {
  aiCalls.push({ url: String(url), init });
  if (String(url).includes("groq")) return new Response(JSON.stringify({ choices: [{ message: { content: JSON.stringify(aiReply) } }] }), { status: 200 });
  return new Response("{}", { status: 500 });
};
let ipN = 0;
const req = (path, { method = "POST", body, token, ip } = {}) => new Request("https://gw.test" + path, { method, headers: { "Content-Type": "application/json", "CF-Connecting-IP": ip || "10.0.0." + (++ipN % 250), ...(token ? { Authorization: "Bearer " + token } : {}) }, body: body === undefined ? undefined : JSON.stringify(body) });
const call = async (path, opts, env = ENV) => { const r = await worker.fetch(req(path, opts), env); return { status: r.status, body: await r.json(), headers: r.headers }; };

test("health is public, reports version and has no CORS", async () => {
  const r = await call("/health", { method: "GET" });
  assert.equal(r.status, 200); assert.equal(r.body.version, 5); assert.equal(r.body.pairing_enabled, true);
  assert.equal(r.headers.get("Access-Control-Allow-Origin"), null);
});
test("protected routes need a valid token", async () => {
  for (const p of ["/v1/command", "/v1/research", "/v1/plan"]) {
    assert.equal((await call(p, { body: { text: "hi" } })).status, 401);
    assert.equal((await call(p, { body: { text: "hi" }, token: "wrong" })).status, 401);
  }
  assert.equal((await call("/v1/command", { body: { text: "x" }, token: "x" }, { ...ENV, JARVIS_API_TOKEN: "" })).status, 401);
});
test("unknown routes 404, wrong method 405", async () => {
  assert.equal((await call("/v1/task", { body: {} })).status, 404);
  assert.equal((await call("/v1/plan", { method: "GET" })).status, 405);
});
test("legacy token: /v1/command unchanged", async () => {
  aiReply = { speech_reply: "Khol raha hoon", action: "launch_app", params: { app_name: "YouTube" } };
  const r = await call("/v1/command", { body: { text: "YouTube kholo", language: "hi-IN" }, token: ENV.JARVIS_API_TOKEN });
  assert.equal(r.status, 200); assert.equal(r.body.action, "launch_app"); assert.equal(r.body.provider, "groq");
});
test("command rejects bad AI output and finance urls", async () => {
  aiReply = { speech_reply: "x", action: "open_url", params: { url: "https://phonepe.com" } };
  assert.equal((await call("/v1/command", { body: { text: "pay" }, token: ENV.JARVIS_API_TOKEN })).status, 502);
  aiReply = { speech_reply: "x", action: "shell", params: {} };
  assert.equal((await call("/v1/command", { body: { text: "x" }, token: ENV.JARVIS_API_TOKEN })).status, 502);
});
test("/v1/plan returns validated steps", async () => {
  aiReply = { speech_reply: "Theek hai", plan: [{ action: "launch_app", params: { app_name: "WhatsApp" }, requires_confirmation: false }, { action: "click_text", params: { target_text: "Search" }, requires_confirmation: true }] };
  const r = await call("/v1/plan", { body: { text: "WhatsApp kholo", language: "hi-IN" }, token: ENV.JARVIS_API_TOKEN });
  assert.equal(r.status, 200); assert.equal(r.body.plan.length, 2);
});
test("/v1/plan rejects unsafe plans", async () => {
  const bad = [
    [{ action: "click_text", params: { target_text: "Pay" }, requires_confirmation: false }],
    [{ action: "launch_app", params: { app_name: "PhonePe UPI" }, requires_confirmation: false }],
    [{ action: "open_url", params: { url: "http://example.com" }, requires_confirmation: false }],
    [{ action: "tap_xy", params: { x: 1.5, y: 2 }, requires_confirmation: true }],
    [{ action: "launch_app", params: { app_name: "X", extra: 1 }, requires_confirmation: false }],
    [],
  ];
  for (const plan of bad) { aiReply = { speech_reply: "x", plan }; assert.equal((await call("/v1/plan", { body: { text: "x" }, token: ENV.JARVIS_API_TOKEN })).status, 502, JSON.stringify(plan)); }
  assert.equal((await call("/v1/plan", { body: { text: "x", extra: 1 }, token: ENV.JARVIS_API_TOKEN })).status, 422);
});
test("pairing issues a working device token; wrong code refused", async () => {
  assert.equal((await call("/v1/auth/pair", { body: { code: "nope" } })).status, 401);
  const r = await call("/v1/auth/pair", { body: { code: ENV.JARVIS_PAIRING_CODE, device_name: "M34" } });
  assert.equal(r.status, 200); assert.match(r.body.token, /^dv1\./);
  aiReply = { speech_reply: "ok", action: "none", params: {} };
  assert.equal((await call("/v1/command", { body: { text: "hi" }, token: r.body.token })).status, 200);
  const tampered = r.body.token.slice(0, -2) + (r.body.token.endsWith("A") ? "BB" : "AA");
  assert.equal((await call("/v1/command", { body: { text: "hi" }, token: tampered })).status, 401);
  assert.equal((await call("/v1/command", { body: { text: "hi" }, token: r.body.token }, { ...ENV, JARVIS_SIGNING_KEY: "other".repeat(10) })).status, 401);
});
test("expired device token refused", async () => {
  const old = await W.issueDeviceToken(ENV, "x", Date.now() - 31 * 86400000);
  assert.equal((await call("/v1/command", { body: { text: "hi" }, token: old.token })).status, 401);
});
test("pairing disabled without secrets; pairing attempts limited per IP", async () => {
  assert.equal((await call("/v1/auth/pair", { body: { code: "x" } }, { ...ENV, JARVIS_PAIRING_CODE: "" })).status, 503);
  let last;
  for (let i = 0; i < 6; i++) last = await call("/v1/auth/pair", { body: { code: "wrong" }, ip: "9.9.9.9" });
  assert.equal(last.status, 429);
});
test("rate limit: 30/min per caller", async () => {
  aiReply = { speech_reply: "ok", action: "none", params: {} };
  let codes = [];
  for (let i = 0; i < 31; i++) codes.push((await call("/v1/command", { body: { text: "hi" }, token: ENV.JARVIS_API_TOKEN, ip: "7.7.7.7" })).status);
  assert.equal(codes.filter(c => c === 200).length, 30); assert.equal(codes.at(-1), 429);
});
test("gemini key sent in header, not URL", async () => {
  aiCalls = [];
  await call("/v1/command", { body: { text: "hi" }, token: ENV.JARVIS_API_TOKEN }, { JARVIS_API_TOKEN: ENV.JARVIS_API_TOKEN, GEMINI_API_KEY: "secret-gem" });
  const g = aiCalls.find(c => c.url.includes("generativelanguage"));
  assert.ok(g); assert.ok(!g.url.includes("secret-gem")); assert.equal(g.init.headers["x-goog-api-key"], "secret-gem");
});
test("research falls back to Gemini search grounding when DuckDuckGo is blocked", async () => {
  const prev = globalThis.fetch;
  globalThis.fetch = async (url, init) => {
    url = String(url);
    if (url.includes("duckduckgo")) return new Response("blocked", { status: 202 });
    if (url.includes("generativelanguage")) {
      const body = JSON.parse(init.body); assert.ok(body.tools?.[0]?.google_search); assert.ok(!url.includes("key="));
      return new Response(JSON.stringify({ candidates: [{ content: { parts: [{ text: "New Delhi" }] }, groundingMetadata: { groundingChunks: [{ web: { uri: "https://example.org/a", title: "example.org" } }] } }] }), { status: 200 });
    }
    return new Response("{}", { status: 500 });
  };
  try {
    const r = await call("/v1/research", { body: { query: "India capital", language: "en-IN" }, token: ENV.JARVIS_API_TOKEN }, { ...ENV, GEMINI_API_KEY: "gk" });
    assert.equal(r.status, 200); assert.equal(r.body.provider, "gemini-search"); assert.equal(r.body.sources.length, 1);
    const r2 = await call("/v1/research", { body: { query: "India capital" }, token: ENV.JARVIS_API_TOKEN });
    assert.equal(r2.status, 502); assert.equal(r2.body.stage, "search_unavailable");
  } finally { globalThis.fetch = prev; }
});
test("extractLinks reads html and lite result links, drops finance hosts", () => {
  const html = `<a class="result__a" href="//duckduckgo.com/l/?uddg=${encodeURIComponent("https://a.com/x")}">A</a><a rel="nofollow" href="https://b.com/y" class='result-link'>B</a><a class="result__a" href="https://mybank.com">C</a>`;
  assert.deepEqual(W.extractLinks(html).map(l => l.url), ["https://a.com/x", "https://b.com/y"]);
});
