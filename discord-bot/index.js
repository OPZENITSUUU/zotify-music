const express = require("express");
const crypto = require("node:crypto");

const PORT = Number(process.env.PORT || 10000);
const CLIENT_ID = process.env.DISCORD_CLIENT_ID || process.env.DISCORD_APPLICATION_ID || "1573592442916307075";
const CLIENT_SECRET = process.env.DISCORD_CLIENT_SECRET;
const SESSION_SECRET = process.env.DISCORD_SESSION_SECRET;
const PUBLIC_BASE_URL = (process.env.PUBLIC_BASE_URL || "https://zotify-discord-bot.onrender.com").replace(/\/$/, "");
const DISCORD_REDIRECT_URI = process.env.DISCORD_REDIRECT_URI || `${PUBLIC_BASE_URL}/auth/discord/callback`;

const app = express();
app.disable("x-powered-by");
app.use(express.json({ limit: "16kb" }));

// OAuth state/tickets are short-lived and single-use. The resulting session is
// stateless HMAC-signed so a Render restart does not invalidate connected apps.
const oauthStates = new Map();
const oauthTickets = new Map();

function randomToken(bytes = 32) {
  return crypto.randomBytes(bytes).toString("base64url");
}
function sha256Base64Url(value) {
  return crypto.createHash("sha256").update(value, "ascii").digest("base64url");
}
function signSession(user) {
  const payload = Buffer.from(JSON.stringify({
    sub: user.id,
    username: user.username,
    global_name: user.global_name || user.username,
    exp: Math.floor(Date.now() / 1000) + 60 * 60 * 24 * 30,
  })).toString("base64url");
  const signature = crypto.createHmac("sha256", SESSION_SECRET).update(payload).digest("base64url");
  return `${payload}.${signature}`;
}
function verifySession(token) {
  if (!SESSION_SECRET || typeof token !== "string") return null;
  const [payload, signature, extra] = token.split(".");
  if (!payload || !signature || extra) return null;
  const expected = crypto.createHmac("sha256", SESSION_SECRET).update(payload).digest();
  let supplied;
  try { supplied = Buffer.from(signature, "base64url"); } catch { return null; }
  if (supplied.length !== expected.length || !crypto.timingSafeEqual(supplied, expected)) return null;
  try {
    const data = JSON.parse(Buffer.from(payload, "base64url").toString("utf8"));
    if (!data.sub || !data.exp || data.exp <= Math.floor(Date.now() / 1000)) return null;
    return data;
  } catch { return null; }
}
function requireSession(req, res, next) {
  const token = (req.get("authorization") || "").replace(/^Bearer\s+/i, "");
  const session = verifySession(token);
  if (!session) return res.status(401).json({ error: "invalid_or_expired_session" });
  req.discordSession = session;
  next();
}
function clean(value, max) {
  return typeof value === "string" ? value.trim().slice(0, max) : "";
}
function prune(map) {
  const now = Date.now();
  for (const [key, value] of map) if (value.expiresAt <= now) map.delete(key);
}

app.get("/", (_req, res) => res.json({ service: "Zotify Discord OAuth broker", ready: true, presence: "client-side" }));
app.get("/health", (_req, res) => res.json({ ok: Boolean(CLIENT_ID && CLIENT_SECRET && SESSION_SECRET) }));

// Start the official Discord OAuth authorization-code flow. The custom app
// redirect is never sent to Discord; Discord redirects only to our HTTPS URL.
function createDiscordAuthorization(req, res, respondWithJson) {
  if (!CLIENT_ID || !CLIENT_SECRET || !SESSION_SECRET) {
    return res.status(503).json({ error: "discord_oauth_not_configured" });
  }
  const appRedirect = req.query.redirect_uri;
  const challenge = req.query.code_challenge;
  if (appRedirect !== "zotify://discord/oauth/callback" ||
      typeof challenge !== "string" || !/^[A-Za-z0-9_-]{43,128}$/.test(challenge) ||
      req.query.code_challenge_method !== "S256") {
    return res.status(400).json({ error: "invalid_authorization_request" });
  }
  prune(oauthStates);
  const state = randomToken(24);
  oauthStates.set(state, {
    appRedirect,
    challenge,
    expiresAt: Date.now() + 10 * 60 * 1000,
  });
  const authorize = new URL("https://discord.com/oauth2/authorize");
  authorize.searchParams.set("client_id", CLIENT_ID);
  authorize.searchParams.set("response_type", "code");
  authorize.searchParams.set("redirect_uri", DISCORD_REDIRECT_URI);
  authorize.searchParams.set("scope", "openid identify sdk.social_layer_presence");
  authorize.searchParams.set("state", state);
  if (respondWithJson) return res.json({ authorize_url: authorize.toString() });
  return res.redirect(302, authorize.toString());
}

// The Android client fetches this JSON endpoint, then opens Discord directly.
// Render remains only the HTTPS callback/token-exchange endpoint; it is never
// shown as an intermediate browser page during authorization.
app.get("/auth/discord/authorize", (req, res) => createDiscordAuthorization(req, res, true));
app.get("/auth/discord", (req, res) => createDiscordAuthorization(req, res, false));

app.get("/auth/discord/callback", async (req, res) => {
  prune(oauthStates);
  const state = oauthStates.get(req.query.state);
  oauthStates.delete(req.query.state);
  if (!state || state.expiresAt <= Date.now()) {
    return res.status(400).send("Discord authorization expired. Return to Zotify and connect again.");
  }
  if (req.query.error || typeof req.query.code !== "string") {
    const target = new URL(state.appRedirect);
    target.searchParams.set("error", "access_denied");
    return res.redirect(302, target.toString());
  }
  try {
    const tokenResponse = await fetch("https://discord.com/api/oauth2/token", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({
        client_id: CLIENT_ID,
        client_secret: CLIENT_SECRET,
        grant_type: "authorization_code",
        code: req.query.code,
        redirect_uri: DISCORD_REDIRECT_URI,
      }),
    });
    const tokenData = await tokenResponse.json();
    if (!tokenResponse.ok || !tokenData.access_token) {
      console.error("Discord OAuth token exchange failed:", tokenData.error || tokenResponse.status);
      return res.status(502).send("Discord could not complete authorization. Please retry from Zotify.");
    }
    const userResponse = await fetch("https://discord.com/api/users/@me", {
      headers: { Authorization: `Bearer ${tokenData.access_token}` },
    });
    const user = await userResponse.json();
    if (!userResponse.ok || !user.id) {
      return res.status(502).send("Discord account lookup failed. Please retry from Zotify.");
    }
    prune(oauthTickets);
    const ticket = randomToken(32);
    oauthTickets.set(ticket, {
      user: { id: user.id, username: user.username, global_name: user.global_name || user.username, avatar: user.avatar || null },
      challenge: state.challenge,
      accessToken: tokenData.access_token,
      refreshToken: tokenData.refresh_token || "",
      expiresIn: Number(tokenData.expires_in) || 0,
      expiresAt: Date.now() + 2 * 60 * 1000,
    });
    const target = new URL(state.appRedirect);
    target.searchParams.set("ticket", ticket);
    return res.redirect(302, target.toString());
  } catch (error) {
    console.error("Discord OAuth callback failed:", error.message);
    return res.status(502).send("Discord authorization failed. Please retry from Zotify.");
  }
});

app.post("/auth/discord/exchange", (req, res) => {
  prune(oauthTickets);
  const ticket = req.body && req.body.ticket;
  const verifier = req.body && req.body.code_verifier;
  const entry = oauthTickets.get(ticket);
  if (!entry || entry.expiresAt <= Date.now() ||
      typeof verifier !== "string" || verifier.length < 43 || verifier.length > 128 ||
      sha256Base64Url(verifier) !== entry.challenge) {
    return res.status(400).json({ error: "invalid_or_expired_ticket" });
  }
  oauthTickets.delete(ticket);
  return res.json({
    access_token: entry.accessToken,
    refresh_token: entry.refreshToken,
    token_type: "Bearer",
    expires_in: entry.expiresIn,
    user: entry.user,
  });
});

app.post("/auth/discord/refresh", async (req, res) => {
  if (!CLIENT_ID || !CLIENT_SECRET) return res.status(503).json({ error: "oauth_not_configured" });
  const refreshToken = typeof req.body?.refresh_token === "string" ? req.body.refresh_token : "";
  if (!refreshToken) return res.status(400).json({ error: "refresh_token_required" });
  try {
    const response = await fetch("https://discord.com/api/oauth2/token", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({
        client_id: CLIENT_ID,
        client_secret: CLIENT_SECRET,
        grant_type: "refresh_token",
        refresh_token: refreshToken,
      }),
    });
    const payload = await response.json().catch(() => ({}));
    if (!response.ok || typeof payload.access_token !== "string") {
      return res.status(401).json({ error: "discord_refresh_failed" });
    }
    return res.json({
      access_token: payload.access_token,
      refresh_token: payload.refresh_token || refreshToken,
      expires_in: Number(payload.expires_in) || 0,
    });
  } catch (error) {
    console.error("Discord token refresh failed:", error.message);
    return res.status(502).json({ error: "discord_refresh_unavailable" });
  }
});

app.listen(PORT, "0.0.0.0", () => console.log(`Discord OAuth broker listening on ${PORT}`));
if (!CLIENT_ID || !CLIENT_SECRET || !SESSION_SECRET) {
  console.warn("Discord OAuth requires DISCORD_CLIENT_ID, DISCORD_CLIENT_SECRET and DISCORD_SESSION_SECRET.");
}
