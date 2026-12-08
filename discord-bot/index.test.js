const assert = require("node:assert/strict");
const test = require("node:test");

process.env.DISCORD_CLIENT_ID = "1573592442916307075";
process.env.DISCORD_CLIENT_SECRET = "test-secret";
const { app, SERVICE_VERSION } = require("./index");

let server;
let baseUrl;

test.before(async () => {
  server = app.listen(0, "127.0.0.1");
  await new Promise((resolve) => server.once("listening", resolve));
  baseUrl = `http://127.0.0.1:${server.address().port}`;
});

test.after(async () => {
  await new Promise((resolve, reject) => server.close((error) => error ? reject(error) : resolve()));
});

test("reports the broker version and OAuth readiness", async () => {
  const response = await fetch(`${baseUrl}/health`);
  assert.equal(response.status, 200);
  assert.deepEqual(await response.json(), {
    ok: true,
    version: SERVICE_VERSION,
    oauth: true,
    presence: "client-side",
  });
});

test("keeps both browser authorization route names available", async () => {
  const query = "?redirect_uri=zotify%3A%2F%2Fdiscord%2Foauth%2Fcallback&code_challenge=" + "a".repeat(43) + "&code_challenge_method=S256";
  for (const route of ["/auth/discord", "/auth/discord/authorize"]) {
    const response = await fetch(`${baseUrl}${route}${query}`, { redirect: "manual" });
    assert.equal(response.status, 302, route);
    assert.match(response.headers.get("location"), /^https:\/\/discord\.com\/oauth2\/authorize\?/);
  }
});

test("rejects malformed PKCE tickets", async () => {
  const response = await fetch(`${baseUrl}/auth/discord/exchange`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ ticket: "missing", code_verifier: "a".repeat(43) }),
  });
  assert.equal(response.status, 400);
  assert.deepEqual(await response.json(), { error: "invalid_or_expired_ticket" });
});
