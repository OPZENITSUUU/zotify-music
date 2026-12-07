# Zotify Discord OAuth broker

This small HTTP service handles Discord's OAuth callback and refresh-token exchange for personal Rich Presence. It does not log in with a bot token or publish playback presence itself.

The Android app publishes Rich Presence directly from the phone through the connected user's OAuth-authorized Discord Social Layer session. This is the Mochy-style client-side model: the user's own profile shows their music, not a shared bot profile. The Poweramp-style Spotify broadcast mode also runs locally on Android.

## Hosting

Only the lightweight OAuth broker needs a public HTTPS endpoint because the Discord OAuth client secret must stay server-side. It does not run an always-online Discord bot or publish a shared bot-profile presence. No DISCORD_BOT_TOKEN is required.

- Runtime: Node 20+
- Build: cd discord-bot && npm install
- Start: cd discord-bot && npm start
- Plan: any HTTPS-capable serverless or web runtime

## Environment

- DISCORD_CLIENT_ID (or DISCORD_APPLICATION_ID): Discord application ID.
- DISCORD_CLIENT_SECRET: OAuth client secret.
- PUBLIC_BASE_URL: public HTTPS service URL.
- DISCORD_REDIRECT_URI: optional; defaults to PUBLIC_BASE_URL/auth/discord/callback.

No bot token is used or required.

## OAuth endpoints

- GET /auth/discord: opens the original browser redirect flow and forwards the user to Discord OAuth.
- GET /auth/discord/authorize: compatibility alias for the same browser flow, retained so older app builds do not receive a 404 during rollout.
- The flow requests openid identify sdk.social_layer_presence with PKCE.
- GET /auth/discord/callback: handles Discord's HTTPS callback and redirects a short-lived, PKCE-bound ticket to the Android app.
- POST /auth/discord/exchange: exchanges that ticket plus the app-held verifier for Discord access/refresh tokens and the user's profile.
- POST /auth/discord/refresh: rotates Discord OAuth tokens.

`GET /health` returns HTTP 200 only when the client ID and secret are configured. Its JSON includes the broker version and `presence: "client-side"`, which makes a stale or misconfigured deployment distinguishable from a healthy OAuth broker.

The app stores access and refresh tokens in Android encrypted storage. Playback activity is sent directly from the app to Discord's Social Layer Gateway; the broker does not receive track titles or playback events. The Android client reuses the repository's shared gateway implementation, including heartbeat watchdogs, reconnect backoff, stale-socket detection, and replay of the last activity after reconnect.

## Discord platform setup

The Discord application must have Social SDK / sdk.social_layer_presence authorization enabled. The registered HTTPS redirect must match DISCORD_REDIRECT_URI.
