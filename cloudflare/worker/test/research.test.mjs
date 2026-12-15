// Phase B: government-job research. Run: node --test cloudflare/worker/test/research.test.mjs
import test from "node:test";
import assert from "node:assert/strict";
if (!crypto.subtle.timingSafeEqual) {
  crypto.subtle.timingSafeEqual = (a, b) => { a = new Uint8Array(a); b = new Uint8Array(b); if (a.length !== b.length) return false; let r = 0; for (let i = 0; i < a.length; i++) r |= a[i] ^ b[i]; return r === 0; };
}
const W = await import("../worker.js");
const ENV = { GROQ_API_KEY: "g", JARVIS_API_TOKEN: "legacy-token-123" };
let n = 0;
const call = async (body, env = ENV) => {
  const r = await W.default.fetch(new Request("https://gw.test/v1/research", { method: "POST", headers: { "Content-Type": "application/json", "CF-Connecting-IP": "10.1.0." + (++n), Authorization: "Bearer " + ENV.JARVIS_API_TOKEN }, body: JSON.stringify(body) }), env);
  return { status: r.status, body: await r.json() };
};
const ddg = links => links.map(([u, t]) => `<a class="result__a" href="//duckduckgo.com/l/?uddg=${encodeURIComponent(u)}">${t}</a>`).join("");
const page = txt => new Response("<html><body><p>" + txt + " ".repeat(5) + "x".repeat(200) + "</p></body></html>", { status: 200, headers: { "content-type": "text/html; charset=utf-8" } });
function mockFetch({ results, pages, groq = "Answer [1]", gemini }) {
  const seen = { groqBodies: [], ddg: [] };
  globalThis.fetch = async (url, init) => {
    url = String(url);
    if (url.includes("duckduckgo")) { seen.ddg.push(decodeURIComponent(url)); return new Response(ddg(results(decodeURIComponent(url))), { status: 200 }); }
    if (url.includes("groq")) { seen.groqBodies.push(JSON.parse(init.body)); return new Response(JSON.stringify({ choices: [{ message: { content: groq } }] }), { status: 200 }); }
    if (url.includes("generativelanguage")) return gemini ? gemini(init) : new Response("{}", { status: 500 });
    if (pages[url]) { const r = pages[url](); Object.defineProperty(r, "url", { value: url }); return r; }
    return new Response("nope", { status: 404 });
  };
  return seen;
}

test("official host rules", () => {
  for (const h of ["ssc.gov.in", "www.upsc.gov.in", "rrbcdg.gov.in", "joinindianarmy.nic.in", "ibps.in", "www.ibps.in"]) assert.ok(W.isOfficialHost(h), h);
  for (const h of ["sarkariresult.com", "gov.in.fake.com", "ssc-gov.in", "freejobalert.com", "nic.in.example.org", "", "ssc.gov.in/path"]) assert.ok(!W.isOfficialHost(h), h);
});

test("government job query detection", () => {
  for (const q of ["SSC CGL 2026 vacancy", "UP police bharti kab aayegi", "railway naukri last date", "सरकारी नौकरी 12वीं पास", "UPSC notification", "agniveer eligibility"]) assert.ok(W.isGovJobQuery(q), q);
  for (const q of ["India capital", "weather in Lucknow", "IPL score today"]) assert.ok(!W.isGovJobQuery(q), q);
});

test("verification levels", () => {
  assert.equal(W.verification([{ url: "https://ssc.gov.in/a", title: "SSC", read: true }]).level, "official_page_read");
  assert.equal(W.verification([{ url: "https://ssc.gov.in/n.pdf", title: "SSC", read: false }, { url: "https://blog.com", read: true }]).level, "official_link_found");
  assert.equal(W.verification([{ url: "https://vertexaisearch.cloud.google.com/r/1", title: "upsc.gov.in", read: false }]).level, "official_link_found");
  assert.equal(W.verification([{ url: "https://sarkariresult.com/x", title: "x", read: true }]).level, "unverified");
});

test("govt mode reads official page first, uses Hinglish structure and adds a verified footer", async () => {
  const prev = globalThis.fetch;
  const seen = mockFetch({
    results: q => q.includes("site:") ? [["https://ssc.gov.in/notice", "SSC CGL notice"], ["https://ssc.gov.in/cgl-2026.pdf", "SSC CGL 2026 PDF"]] : [["https://sarkariresult.com/ssc", "Blog"], ["https://ssc.gov.in/notice", "SSC notice"]],
    pages: { "https://ssc.gov.in/notice": () => page("SSC CGL 2026 last date 30 June"), "https://sarkariresult.com/ssc": () => page("SSC CGL 2026 blog copy") }
  });
  try {
    const r = await call({ query: "SSC CGL 2026 vacancy last date", language: "hi-IN" });
    assert.equal(r.status, 200);
    assert.equal(r.body.mode, "govt_jobs");
    assert.equal(r.body.verification.level, "official_page_read");
    assert.equal(r.body.sources[0].url, "https://ssc.gov.in/notice");
    assert.ok(r.body.answer.includes("✅ Official site padhi gayi: ssc.gov.in"));
    assert.ok(seen.ddg.some(u => u.includes("site:gov.in")) && seen.ddg.some(u => u.includes("site:nic.in")));
    const sys = seen.groqBodies[0].messages[0].content;
    assert.ok(sys.includes("Hinglish") && sys.includes("never Devanagari") && sys.includes("Never invent dates"));
    const user = seen.groqBodies[0].messages.at(-1).content;
    assert.ok(user.indexOf("[OFFICIAL]") < user.indexOf("[UNOFFICIAL]"));
    // the PDF was found but not read; it is listed, not claimed as read
    assert.ok(r.body.verification.official_sources.some(o => o.url.endsWith(".pdf") && !o.read));
  } finally { globalThis.fetch = prev; }
});

test("govt mode with only unofficial sources is marked not verified", async () => {
  const prev = globalThis.fetch;
  mockFetch({ results: () => [["https://sarkariresult.com/up", "Blog"]], pages: { "https://sarkariresult.com/up": () => page("UP police bharti 2026") } });
  try {
    const r = await call({ query: "UP police bharti 2026", language: "en-IN" });
    assert.equal(r.status, 200); assert.equal(r.body.verification.level, "unverified");
    assert.ok(r.body.answer.includes("⚠️ Not verified"));
  } finally { globalThis.fetch = prev; }
});

test("govt mode grounded fallback marks official citations as found, not read", async () => {
  const prev = globalThis.fetch;
  mockFetch({
    results: () => [], pages: {},
    gemini: init => {
      assert.ok(JSON.parse(init.body).systemInstruction.parts[0].text.includes("official Indian government websites"));
      return new Response(JSON.stringify({ candidates: [{ content: { parts: [{ text: "UPSC CSE details" }] }, groundingMetadata: { groundingChunks: [{ web: { uri: "https://vertexaisearch.cloud.google.com/r/1", title: "upsc.gov.in" } }] } }] }), { status: 200 });
    }
  });
  try {
    const r = await call({ query: "UPSC CSE 2026 notification", language: "hi-IN" }, { ...ENV, GEMINI_API_KEY: "gk" });
    assert.equal(r.status, 200); assert.equal(r.body.provider, "gemini-search");
    assert.equal(r.body.verification.level, "official_link_found");
    assert.ok(r.body.answer.includes("🟡 Official link mila (upsc.gov.in)"));
  } finally { globalThis.fetch = prev; }
});

test("general questions keep the old behaviour and shape", async () => {
  const prev = globalThis.fetch;
  mockFetch({ results: () => [["https://a.com/x", "A"]], pages: { "https://a.com/x": () => page("Delhi") } });
  try {
    const r = await call({ query: "India capital", language: "en-IN" });
    assert.equal(r.status, 200); assert.equal(r.body.mode, undefined); assert.equal(r.body.verification, undefined);
    assert.deepEqual(r.body.steps_completed, ["web_search", "read_pages", "compare_sources", "generate_answer"]);
    assert.equal((await call({ query: "x y", mode: "bad" })).status, 422);
  } finally { globalThis.fetch = prev; }
});

test("an unrelated official page is not counted as verification", async () => {
  const prev = globalThis.fetch;
  mockFetch({
    results: () => [["https://ctet.nic.in/", "CTET"], ["https://sarkariresult.com/cgl", "SSC CGL 2026"]],
    pages: { "https://ctet.nic.in/": () => page("Central Teacher Eligibility Test information bulletin"), "https://sarkariresult.com/cgl": () => page("SSC CGL 2026 dates") }
  });
  try {
    const r = await call({ query: "SSC CGL 2026 notification", language: "hi-IN" });
    assert.equal(r.status, 200);
    assert.deepEqual(r.body.sources.map(s => s.url), ["https://sarkariresult.com/cgl"]);
    assert.equal(r.body.verification.level, "unverified");
    assert.ok(!r.body.answer.includes("✅") && r.body.answer.includes("⚠️"));
  } finally { globalThis.fetch = prev; }
});
test("key terms keep exam words and drop generic ones", () => {
  assert.deepEqual(W.keyTerms("SSC CGL 2026 notification eligibility last date"), ["ssc", "cgl", "2026"]);
  assert.ok(W.isRelevant("Staff Selection Commission SSC CGL exam", ["ssc", "cgl", "2026"]));
  assert.ok(!W.isRelevant("CTET bulletin", ["ssc", "cgl", "2026"]));
});
