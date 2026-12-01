/**
 * Additive /v1/plan route for the existing AMRISH VOICE OS Worker.
 * Merge this handler into the existing Worker; do not replace the live Worker
 * until its current /v1/command implementation and bindings have been audited.
 */
const ACTIONS = new Set([
  "launch_app", "open_dialer", "click_text", "type_text",
  "tap_xy", "global_action", "open_url", "none"
]);
const GLOBALS = new Set([
  "HOME", "BACK", "RECENTS", "NOTIFICATIONS", "QUICK_SETTINGS", "POWER_DIALOG"
]);
const FINANCE_HOST_HINTS = [
  "bank", "banking", "upi", "phonepe", "paytm", "gpay", "wallet",
  "trading", "broker", "investment", "demat", "stock"
];

function json(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store", "x-content-type-options": "nosniff" }
  });
}
function validateStep(step) {
  if (!step || typeof step !== "object" ||
      Object.keys(step).sort().join(",") !== "action,params,requires_confirmation") {
    throw new Error("Invalid step envelope");
  }
  if (typeof step.requires_confirmation !== "boolean" || !ACTIONS.has(step.action)) {
    throw new Error("Invalid step action");
  }
  const p = step.params;
  if (!p || typeof p !== "object" || Array.isArray(p)) throw new Error("Invalid params");
  const schemas = {
    none: [[], []],
    launch_app: [["app_name", "package"], ["app_name"]],
    open_dialer: [["phone_number"], []],
    click_text: [["target_text"], ["target_text"]],
    type_text: [["input_text"], ["input_text"]],
    tap_xy: [["x", "y"], ["x", "y"]],
    global_action: [["global_type"], ["global_type"]],
    open_url: [["url"], ["url"]]
  };
  const [allowed, required] = schemas[step.action];
  if (Object.keys(p).some(k => !allowed.includes(k)) ||
      required.some(k => !(k in p))) throw new Error("Unexpected or missing parameters");
  for (const [k, v] of Object.entries(p)) {
    if (["x", "y"].includes(k)) {
      if (!Number.isInteger(v) || v < 0 || v > 10000) throw new Error("Invalid coordinates");
    } else if (typeof v !== "string" || v.length > 4000) {
      throw new Error("Invalid string parameter");
    }
  }
  if (step.action === "global_action" && !GLOBALS.has(p.global_type)) {
    throw new Error("Unsupported global action");
  }
  if (step.action === "launch_app" && !(p.app_name || p.package)) {
    throw new Error("Missing app target");
  }
  if (step.action === "click_text" && !p.target_text.trim()) throw new Error("Empty click target");
  if (step.action === "type_text" && !p.input_text.trim()) throw new Error("Empty input");
  if (step.action === "open_url") {
    let u;
    try { u = new URL(p.url); } catch { throw new Error("Invalid URL"); }
    if (u.protocol !== "https:" || !u.hostname ||
        FINANCE_HOST_HINTS.some(x => u.hostname.toLowerCase().includes(x))) {
      throw new Error("URL is not allowed");
    }
  }
  if (["click_text", "type_text", "tap_xy"].includes(step.action) &&
      !step.requires_confirmation) throw new Error("Explicit confirmation required");
  return {
    action: step.action,
    params: p,
    requires_confirmation: step.requires_confirmation
  };
}

export async function handlePlanRequest(request, env) {
  if (request.method !== "POST") return json({ error: "Method not allowed" }, 405);
  if (!env.GROQ_API_KEY) return json({ error: "AI gateway is not configured" }, 503);

  // Apply the same authentication mechanism as the existing command route here.
  // Do not invent a second token or embed a permanent secret in the Android APK.
  const body = await request.json().catch(() => null);
  if (!body || Object.keys(body).some(k => !["text", "language"].includes(k)) ||
      typeof body.text !== "string" || !body.text.trim() || body.text.length > 1500 ||
      !["hi-IN", "en-IN"].includes(body.language || "hi-IN")) {
    return json({ error: "Invalid request" }, 400);
  }

  const system = `You are a careful Android task planner. Return JSON with exactly speech_reply and plan.
plan has 1-8 ordered steps; each step exactly action, params, requires_confirmation.
Allowed actions: launch_app, open_dialer, click_text, type_text, tap_xy, global_action, open_url, none.
Never create shell commands, financial actions, banking/UPI/wallet/trading/investment workflows,
messages, purchases, deletion or form submissions. Do not invent coordinates or UI labels.
type_text, click_text and tap_xy always require_confirmation=true. open_url must be explicit HTTPS
and not a financial host. Use none if unsafe or unclear. Return JSON only.`;

  const response = await fetch("https://api.groq.com/openai/v1/chat/completions", {
    method: "POST",
    headers: {
      "authorization": `Bearer ${env.GROQ_API_KEY}`,
      "content-type": "application/json"
    },
    body: JSON.stringify({
      model: env.GROQ_MODEL || "llama-3.3-70b-versatile",
      temperature: 0,
      max_tokens: 900,
      response_format: { type: "json_object" },
      messages: [
        { role: "system", content: system },
        { role: "user", content: `Language: ${body.language || "hi-IN"}\nTask: ${body.text}` }
      ]
    })
  });
  if (!response.ok) return json({ error: "AI provider error" }, 502);

  try {
    const result = await response.json();
    const raw = JSON.parse(result.choices[0].message.content);
    if (!raw || Object.keys(raw).sort().join(",") !== "plan,speech_reply" ||
        typeof raw.speech_reply !== "string" || raw.speech_reply.length > 500 ||
        !Array.isArray(raw.plan) || raw.plan.length < 1 || raw.plan.length > 8) {
      throw new Error("Invalid plan envelope");
    }
    return json({
      speech_reply: raw.speech_reply,
      plan: raw.plan.map(validateStep)
    });
  } catch {
    return json({ error: "AI plan did not match the task contract" }, 502);
  }
}
