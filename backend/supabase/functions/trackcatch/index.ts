// TrackCatch backend — Supabase Edge Function (Deno).
//
// Routes (all under https://<project>.supabase.co/functions/v1/trackcatch):
//   GET  /health            -> { ok, provider, providerConfigured, googleConfigured }
//   GET  /config            -> { googleClientId }   (public value the app needs to start sign-in)
//   POST /recognize         -> body: WAV audio (audio/wav). Returns normalised match JSON.
//   GET  /oauth-callback    -> HTTPS URL Google redirects to; 302-bounces code+state into the app.
//   POST /google-token      -> { code, code_verifier, redirect_uri } -> Google tokens (adds client secret)
//   POST /google-refresh    -> { refresh_token } -> fresh access token (adds client secret)
//
// Secrets (set with `supabase secrets set ...`, never in the APK):
//   RECOGNITION_PROVIDER   "audiotag", "audd" or "acrcloud". If unset: audiotag when
//                          AUDIOTAG_API_KEY is set, otherwise audd.
//   AUDIOTAG_API_KEY       for AudioTag.info (free plan: 3 hours of audio a month, non-commercial)
//   AUDD_API_TOKEN         for AudD
//   ACR_HOST, ACR_ACCESS_KEY, ACR_ACCESS_SECRET   for ACRCloud
//   GOOGLE_CLIENT_ID, GOOGLE_CLIENT_SECRET          Google Cloud OAuth "Web application" client
//   TRACKCATCH_APP_KEY     optional; if set, requests must send header x-trackcatch-key with this value
//
// Deploy with JWT verification OFF (Google's browser redirect cannot send a Supabase JWT):
//   supabase functions deploy trackcatch --no-verify-jwt

const PROVIDER = (
  Deno.env.get("RECOGNITION_PROVIDER") || (Deno.env.get("AUDIOTAG_API_KEY") ? "audiotag" : "audd")
).toLowerCase();
const APP_KEY = Deno.env.get("TRACKCATCH_APP_KEY") ?? "";
const GOOGLE_CLIENT_ID = Deno.env.get("GOOGLE_CLIENT_ID") ?? "";
const GOOGLE_CLIENT_SECRET = Deno.env.get("GOOGLE_CLIENT_SECRET") ?? "";
const MAX_BYTES = 1_500_000; // ~45 s of 16 kHz mono 16-bit audio; the app sends 12 s

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });

function providerConfigured(): boolean {
  if (PROVIDER === "audiotag") return !!Deno.env.get("AUDIOTAG_API_KEY");
  if (PROVIDER === "acrcloud") {
    return !!(Deno.env.get("ACR_HOST") && Deno.env.get("ACR_ACCESS_KEY") && Deno.env.get("ACR_ACCESS_SECRET"));
  }
  return !!Deno.env.get("AUDD_API_TOKEN");
}

type Match = {
  matched: boolean;
  title?: string;
  artist?: string;
  album?: string;
  youtubeId?: string | null;
  isrc?: string | null;
  score?: number | null;
  provider: string;
};

async function recognizeAudd(audio: Uint8Array<ArrayBuffer>): Promise<Match> {
  const form = new FormData();
  form.append("api_token", Deno.env.get("AUDD_API_TOKEN")!);
  form.append("return", "apple_music,spotify");
  form.append("file", new Blob([audio], { type: "audio/wav" }), "clip.wav");
  const res = await fetch("https://api.audd.io/", { method: "POST", body: form });
  const data = await res.json();
  if (data.status !== "success") {
    throw new Error(`AudD error: ${data?.error?.error_message ?? res.status}`);
  }
  const r = data.result;
  if (!r) return { matched: false, provider: "audd" };
  return {
    matched: true,
    title: r.title ?? "",
    artist: r.artist ?? "",
    album: r.album ?? r.spotify?.album?.name ?? "",
    youtubeId: null,
    isrc: r.spotify?.external_ids?.isrc ?? r.apple_music?.isrc ?? null,
    score: null, // AudD only returns a result when it is a match
    provider: "audd",
  };
}

// AudioTag.info: upload starts an async job, then poll get_result with the returned token.
async function recognizeAudioTag(audio: Uint8Array<ArrayBuffer>): Promise<Match> {
  const apikey = Deno.env.get("AUDIOTAG_API_KEY")!;
  const url = "https://audiotag.info/api";
  const form = new FormData();
  form.append("apikey", apikey);
  form.append("action", "identify");
  form.append("file", new Blob([audio], { type: "audio/wav" }), "clip.wav");
  const start = await (await fetch(url, { method: "POST", body: form })).json();
  if (!start?.success || !start?.token) throw new Error(`AudioTag error: ${start?.error ?? "no token"}`);

  const deadline = Date.now() + 18_000; // the app waits 25 s per attempt
  while (Date.now() < deadline) {
    await new Promise((r) => setTimeout(r, 700));
    const body = new URLSearchParams({ apikey, action: "get_result", token: start.token });
    const res = await (await fetch(url, { method: "POST", body })).json();
    if (!res?.success) throw new Error(`AudioTag error: ${res?.error ?? "unknown"}`);
    if (res.result === "wait") continue;
    if (res.result !== "found") return { matched: false, provider: "audiotag" };
    const best = [...(res.data ?? [])].sort((a, b) => (b.confidence ?? 0) - (a.confidence ?? 0))[0];
    const t = best?.tracks?.[0];
    if (!t) return { matched: false, provider: "audiotag" };
    return {
      matched: true,
      title: String(t[0] ?? ""),
      artist: String(t[1] ?? ""),
      album: String(t[2] ?? ""),
      youtubeId: null,
      isrc: null,
      score: null, // AudioTag only reports "found" for matches; its confidence scale isn't documented
      provider: "audiotag",
    };
  }
  return { matched: false, provider: "audiotag" }; // still processing: treat as no match this attempt
}

async function hmacSha1Base64(secret: string, message: string): Promise<string> {
  const key = await crypto.subtle.importKey(
    "raw", new TextEncoder().encode(secret), { name: "HMAC", hash: "SHA-1" }, false, ["sign"],
  );
  const sig = new Uint8Array(await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(message)));
  let bin = "";
  sig.forEach((b) => (bin += String.fromCharCode(b)));
  return btoa(bin);
}

async function recognizeAcr(audio: Uint8Array<ArrayBuffer>): Promise<Match> {
  const host = Deno.env.get("ACR_HOST")!;
  const accessKey = Deno.env.get("ACR_ACCESS_KEY")!;
  const secret = Deno.env.get("ACR_ACCESS_SECRET")!;
  const timestamp = Math.floor(Date.now() / 1000).toString();
  const stringToSign = ["POST", "/v1/identify", accessKey, "audio", "1", timestamp].join("\n");
  const signature = await hmacSha1Base64(secret, stringToSign);

  const form = new FormData();
  form.append("access_key", accessKey);
  form.append("data_type", "audio");
  form.append("signature_version", "1");
  form.append("signature", signature);
  form.append("timestamp", timestamp);
  form.append("sample_bytes", audio.length.toString());
  form.append("sample", new Blob([audio], { type: "audio/wav" }), "clip.wav");

  const res = await fetch(`https://${host}/v1/identify`, { method: "POST", body: form });
  const data = await res.json();
  const code = data?.status?.code;
  if (code === 1001) return { matched: false, provider: "acrcloud" }; // no result
  if (code !== 0) throw new Error(`ACRCloud error ${code}: ${data?.status?.msg}`);
  const m = data.metadata?.music?.[0];
  if (!m) return { matched: false, provider: "acrcloud" };
  return {
    matched: true,
    title: m.title ?? "",
    artist: (m.artists ?? []).map((a: { name: string }) => a.name).join(", "),
    album: m.album?.name ?? "",
    youtubeId: m.external_metadata?.youtube?.vid ?? null,
    isrc: m.external_ids?.isrc ?? null,
    score: typeof m.score === "number" ? Math.round(m.score) : null,
    provider: "acrcloud",
  };
}

function callbackRedirect(url: URL): Response {
  // Supabase rewrites text/html to text/plain on *.supabase.co, so instead of a page we send a
  // 302 straight into the app. Chrome-based browsers follow redirects to intent:// URLs when the
  // navigation started from a user tap (the "Continue" button on Google's consent screen).
  const qs = url.search; // code + state (or error) from Google, with leading "?"
  const intentUrl = `intent://callback${qs}#Intent;scheme=trackcatch;package=com.trackcatch.app;end`;
  return new Response(
    "Returning to TrackCatch. If nothing happens, open TrackCatch and tap Connect again.",
    { status: 302, headers: { location: intentUrl, "content-type": "text/plain", "cache-control": "no-store" } },
  );
}

async function googleToken(params: Record<string, string>): Promise<Response> {
  if (!GOOGLE_CLIENT_ID || !GOOGLE_CLIENT_SECRET) return json({ error: "Google client not configured on backend" }, 500);
  const body = new URLSearchParams({ client_id: GOOGLE_CLIENT_ID, client_secret: GOOGLE_CLIENT_SECRET, ...params });
  const res = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body,
  });
  const text = await res.text();
  // Pass Google's answer through (status included) so the app can spot invalid_grant.
  return new Response(text, { status: res.status, headers: { "content-type": "application/json" } });
}

Deno.serve(async (req) => {
  const url = new URL(req.url);
  const path = url.pathname.replace(/^.*\/trackcatch/, "") || "/";

  if (req.method === "GET" && path === "/oauth-callback") return callbackRedirect(url);

  if (APP_KEY && req.headers.get("x-trackcatch-key") !== APP_KEY) {
    return json({ error: "unauthorised" }, 401);
  }

  if (req.method === "GET" && path === "/health") {
    return json({
      ok: true, provider: PROVIDER, providerConfigured: providerConfigured(),
      googleConfigured: !!(GOOGLE_CLIENT_ID && GOOGLE_CLIENT_SECRET),
    });
  }

  if (req.method === "GET" && path === "/config") return json({ googleClientId: GOOGLE_CLIENT_ID });

  if (req.method === "POST" && path === "/google-token") {
    const b = await req.json().catch(() => ({}));
    if (!b.code || !b.code_verifier || !b.redirect_uri) return json({ error: "missing code, code_verifier or redirect_uri" }, 400);
    // Only allow our own callback as redirect_uri.
    if (!String(b.redirect_uri).endsWith("/trackcatch/oauth-callback")) return json({ error: "bad redirect_uri" }, 400);
    return googleToken({
      grant_type: "authorization_code", code: b.code, code_verifier: b.code_verifier, redirect_uri: b.redirect_uri,
    });
  }

  if (req.method === "POST" && path === "/google-refresh") {
    const b = await req.json().catch(() => ({}));
    if (!b.refresh_token) return json({ error: "missing refresh_token" }, 400);
    return googleToken({ grant_type: "refresh_token", refresh_token: b.refresh_token });
  }

  if (req.method === "POST" && path === "/recognize") {
    if (!providerConfigured()) return json({ error: "Recognition provider key not set on the backend" }, 500);
    const audio = new Uint8Array(await req.arrayBuffer());
    if (audio.length < 1000) return json({ error: "Audio clip too short" }, 400);
    if (audio.length > MAX_BYTES) return json({ error: "Audio clip too large" }, 413);
    try {
      const match = PROVIDER === "acrcloud" ? await recognizeAcr(audio)
        : PROVIDER === "audiotag" ? await recognizeAudioTag(audio)
        : await recognizeAudd(audio);
      return json(match);
    } catch (e) {
      return json({ error: String((e as Error).message ?? e) }, 502);
    }
  }

  return json({ error: "not found" }, 404);
});
