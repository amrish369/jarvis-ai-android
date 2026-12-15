// Run: node cloudflare/worker/test/agent.test.mjs
import assert from "node:assert/strict";
import { timingSafeEqual } from "node:crypto";
// Cloudflare Workers provide crypto.subtle.timingSafeEqual; Node does not.
if (!crypto.subtle.timingSafeEqual) crypto.subtle.timingSafeEqual = (a, b) => timingSafeEqual(Buffer.from(a), Buffer.from(b));
const { default: worker,  validateAgentDecision, isRiskyLabel, agentStep, repeatsSuccess, agentLLM } = await import("../worker.js");

const ok = (d, screen = "") => validateAgentDecision(d, screen);
const bad = (d, screen = "") => assert.throws(() => validateAgentDecision(d, screen));

// basic actions
assert.equal(ok({ speech_reply: "YouTube khol raha hoon", action: "youtube", params: { query: "lofi" }, done: true }).action, "youtube");
assert.deepEqual(ok({ speech_reply: "x", action: "set_alarm", params: { hour: "6", minute: 30 }, done: true }).params, { hour: 6, minute: 30 });
assert.equal(ok({ speech_reply: "x", action: "wait", params: { seconds: 99 } }).params.seconds, 10);
assert.equal(ok({ speech_reply: "x", action: "torch", params: { state: "ON" } }).params.state, "on");
assert.equal(ok({ speech_reply: "x", action: "none", params: {} }).done, true);
// rejects
bad({ speech_reply: "x", action: "shell", params: {} });
bad({ speech_reply: "x", action: "open_url", params: { url: "http://example.com" } });
bad({ speech_reply: "x", action: "open_url", params: { url: "https://onlinesbi.bank.in" } });
bad({ speech_reply: "x", action: "launch_app", params: { app_name: "PhonePe" } });
bad({ speech_reply: "x", action: "set_alarm", params: { hour: 25, minute: 0 } });
bad({ speech_reply: "x", action: "call", params: {} });
bad({ speech_reply: "x", action: "volume", params: { direction: "sideways" } });
// confirmations
const screen = '[0] text "Rahul"\n[3] button "Send"\n[4] input "Message"';
assert.equal(ok({ speech_reply: "x", action: "click", params: { index: 3 } }, screen).requires_confirmation, true);
assert.equal(ok({ speech_reply: "x", action: "click", params: { index: 4 } }, screen).requires_confirmation, false);
assert.equal(ok({ speech_reply: "x", action: "call", params: { contact_name: "Papa" } }).requires_confirmation, true);
assert.equal(ok({ speech_reply: "x", action: "click_text", params: { target_text: "Pay now" } }).requires_confirmation, true);
assert.ok(isRiskyLabel("Delete chat") && !isRiskyLabel("Search"));

// routing
const env = { JARVIS_API_TOKEN: "t0k3n-test" };
const call = (path, body, token = env.JARVIS_API_TOKEN) => worker.fetch(new Request("https://x" + path, { method: "POST", headers: { Authorization: "Bearer " + token, "Content-Type": "application/json" }, body: JSON.stringify(body) }), env);
assert.equal((await call("/v1/agent/step", { goal: "x" }, "wrong")).status, 401);
assert.equal((await call("/v1/agent/step", { goal: "" })).status, 422);
assert.equal((await call("/v1/task", { text: "x" })).status, 404);
const h = await worker.fetch(new Request("https://x/health"), env);
assert.equal((await h.json()).version, 7);

// agent with a mocked provider
const realFetch = globalThis.fetch;
globalThis.fetch = async () => new Response(JSON.stringify({ choices: [{ message: { content: '{"speech_reply":"Send kar raha hoon","action":"click","params":{"index":3},"done":true}' } }] }), { status: 200 });
const r = await agentStep({ goal: "Rahul ko hi bhejo", steps: [], screen }, { GROQ_API_KEY: "k" });
assert.equal(r.action, "click"); assert.equal(r.requires_confirmation, true); assert.equal(r.provider, "groq");
const limit = await agentStep({ goal: "x", steps: Array(25).fill({ action: "wait", ok: true }) }, { GROQ_API_KEY: "k" });
assert.equal(limit.done, true);

// vision: tap_point only with a screenshot, coordinates 0-1000, risky labels need confirmation
const { validScreenshot } = await import("../worker.js");
bad({ speech_reply: "x", action: "tap_point", params: { x: 500, y: 500 } });
assert.equal(validateAgentDecision({ speech_reply: "Like daba raha hoon", action: "tap_point", params: { x: "512", y: 300, label: "Like" } }, "", { vision: true }).params.x, 512);
assert.throws(() => validateAgentDecision({ speech_reply: "x", action: "tap_point", params: { x: 1200, y: 10 } }, "", { vision: true }));
assert.equal(validateAgentDecision({ speech_reply: "x", action: "tap_point", params: { x: 10, y: 10, label: "Send" } }, "", { vision: true }).requires_confirmation, true);
const shot = "A".repeat(400);
assert.ok(validScreenshot(shot) && !validScreenshot("not base64!") && !validScreenshot("QQ=="));
assert.equal((await call("/v1/agent/step", { goal: "x", screenshot: "bad data!!" })).status, 422);

// screenshot goes to Gemini with the image inline
let sentToGemini = null;
globalThis.fetch = async (url, init) => {
  if (String(url).includes("generativelanguage")) {
    sentToGemini = JSON.parse(init.body);
    return new Response(JSON.stringify({ candidates: [{ content: { parts: [{ text: '{"speech_reply":"Icon daba raha hoon","action":"tap_point","params":{"x":850,"y":120,"label":"Search icon"},"done":false}' }] } }] }), { status: 200 });
  }
  return new Response("{}", { status: 500 });
};
const v = await agentStep({ goal: "search kholo", steps: [], screen: "", screenshot: shot }, { GEMINI_API_KEY: "g", GROQ_API_KEY: "k" });
assert.equal(v.action, "tap_point"); assert.equal(v.provider, "gemini-vision"); assert.equal(v.requires_confirmation, false);
assert.equal(sentToGemini.contents[0].parts[1].inline_data.mime_type, "image/jpeg");

// vision failure falls back to the text agent, which cannot use tap_point
globalThis.fetch = async (url) => String(url).includes("generativelanguage")
  ? new Response("{}", { status: 503 })
  : new Response(JSON.stringify({ choices: [{ message: { content: '{"speech_reply":"Back","action":"global_action","params":{"global_type":"BACK"},"done":false}' } }] }), { status: 200 });
const f = await agentStep({ goal: "x", steps: [], screen: "", screenshot: shot }, { GEMINI_API_KEY: "g", GROQ_API_KEY: "k" });
assert.equal(f.action, "global_action"); assert.equal(f.provider, "groq");

// v5: never open the same app twice; experience notes reach the AI; bad experience field rejected
assert.ok(repeatsSuccess([{ action: "launch_app", params: { app_name: "YouTube" }, ok: true }], "launch_app", { app_name: "YouTube" }));
assert.ok(!repeatsSuccess([{ action: "launch_app", params: { app_name: "YouTube" }, ok: false }], "launch_app", { app_name: "YouTube" }));
assert.ok(!repeatsSuccess([{ action: "click", params: { index: 2 }, ok: true }], "click", { index: 2 }));
let prompt = "";
globalThis.fetch = async (url, init) => {
  prompt = JSON.parse(init.body).messages.map(m => m.content).join("\n");
  return new Response(JSON.stringify({ choices: [{ message: { content: '{"speech_reply":"YouTube khol raha hoon","action":"launch_app","params":{"app_name":"YouTube"},"done":false}' } }] }), { status: 200 });
};
const again = await agentStep({ goal: "youtube kholo", steps: [{ action: "launch_app", params: { app_name: "YouTube" }, ok: true }], screen: "x", experience: '- "youtube kholo" WORKED: launch_app{app_name:YouTube}' }, { GROQ_API_KEY: "k" });
assert.equal(again.action, "none"); assert.equal(again.done, true);
assert.ok(prompt.includes("Past experience") && prompt.includes("never turn on TalkBack"));
assert.equal((await call("/v1/agent/step", { goal: "x", experience: 5 })).status, 422);
assert.equal((await call("/v1/agent/step", { goal: "x", experience: "y".repeat(1600) })).status, 422);

// v6: Gemini first, notepad comes back, screen-change info reaches the prompt
let geminiBody = null;
globalThis.fetch = async (url, init) => {
  if (String(url).includes("generativelanguage")) {
    geminiBody = JSON.parse(init.body);
    return new Response(JSON.stringify({ candidates: [{ content: { parts: [{ text: '{"thought":"Search box par tap","notepad":"[x] YouTube khula [ ] search","speech_reply":"","action":"click","params":{"index":2},"done":false}' }] } }] }), { status: 200 });
  }
  throw Error("groq must not be called");
};
const g = await agentStep({ goal: "youtube par lofi chalao", steps: [{ action: "launch_app", params: { app_name: "YouTube" }, ok: true, screen_changed: true }, { action: "click", params: { index: 5 }, ok: true, screen_changed: false }], screen: "[2] button \"Search\"", notepad: "[ ] open YouTube" }, { GEMINI_API_KEY: "g", GROQ_API_KEY: "k" });
assert.equal(g.provider, "gemini"); assert.equal(g.notepad, "[x] YouTube khula [ ] search"); assert.equal(g.action, "click");
const sentText = geminiBody.contents[0].parts[0].text;
assert.ok(sentText.includes("screen UNCHANGED") && sentText.includes("screen changed") && sentText.includes("[ ] open YouTube"));
assert.ok(geminiBody.systemInstruction.parts[0].text.includes("REFLECT"));

// Gemini rate-limited -> Groq 120b; Groq 120b limited too -> 20b; all limited -> busy (503)
const used = [];
globalThis.fetch = async (url, init) => {
  if (String(url).includes("generativelanguage")) { used.push("gemini"); return new Response("{}", { status: 429 }); }
  const m = JSON.parse(init.body).model; used.push(m);
  if (m === "openai/gpt-oss-120b") return new Response("{}", { status: 429 });
  return new Response(JSON.stringify({ choices: [{ message: { content: '{"speech_reply":"","action":"wait","params":{"seconds":2},"done":false}' } }] }), { status: 200 });
};
const fb = await agentLLM([{ role: "system", content: "s" }, { role: "user", content: "u" }], { GEMINI_API_KEY: "g", GROQ_API_KEY: "k" });
assert.equal(fb.provider, "groq-20b"); assert.deepEqual(used, ["gemini", "openai/gpt-oss-120b", "openai/gpt-oss-20b"]);
globalThis.fetch = async () => new Response("{}", { status: 429 });
await assert.rejects(() => agentLLM([{ role: "user", content: "u" }], { GEMINI_API_KEY: "g", GROQ_API_KEY: "k" }), e => e.busy === true);
assert.equal((await call("/v1/agent/step", { goal: "x", notepad: 7 })).status, 422);

// v7: play goals — youtube is never "done", and repeating the search is not success
assert.ok(!repeatsSuccess([{ action: "youtube", params: { query: "kesariya" }, ok: true }], "youtube", { query: "kesariya" }, { playback: true }));
assert.ok(repeatsSuccess([{ action: "youtube", params: { query: "kesariya" }, ok: true }], "youtube", { query: "kesariya" }));
globalThis.fetch = async () => new Response(JSON.stringify({ choices: [{ message: { content: '{"speech_reply":"Gaana chal raha hai","action":"youtube","params":{"query":"kesariya"},"done":true}' } }] }), { status: 200 });
const play = await agentStep({ goal: "kesariya gaana chalao", steps: [], screen: "x", playback_required: true }, { GROQ_API_KEY: "k" });
assert.equal(play.action, "youtube");
assert.equal(play.done, false);
const rep2 = await agentStep({ goal: "kesariya gaana chalao", steps: [{ action: "youtube", params: { query: "kesariya" }, ok: true }], screen: "x", playback_required: true }, { GROQ_API_KEY: "k" });
assert.equal(rep2.action, "youtube"); // passed to the phone, which verifies/recovers instead of ending
assert.equal(rep2.done, false);
const notPlay = await agentStep({ goal: "youtube par kesariya search karo", steps: [], screen: "x" }, { GROQ_API_KEY: "k" });
assert.equal(notPlay.done, true);
assert.equal((await call("/v1/agent/step", { goal: "x", playback_required: "yes" })).status, 422);
globalThis.fetch = realFetch;
console.log("worker tests passed");
