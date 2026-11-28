# Zotify Discord OAuth broker

This small HTTP service handles Discord's OAuth callback and refresh-token exchange. It does not run a Discord bot, log in with a bot token, or publish playback presence.

The Android app publishes Rich Presence directly from the phone through the connected user's OAuth-authorized Discord Social Layer session. This is the Mochy-style client-side model: the user's own profile shows their music, not a shared bot profile. The Poweramp-style Spotify broadcast mode also runs locally on Android.

## Hosting

Only the lightweight OAuth broker needs a public HTTPS endpoint because the Discord OAuth client secret must stay server-side. There is no always-online Discord bot process and no DISCORD_BOT_TOKEN requirement.

- Runtime: Node 20+
- Build: cd discord-bot && npm install
- Start: cd discord-bot && npm start
- Plan: any HTTPS-capable serverless or web runtime

## Environment

- DISCORD_CLIENT_ID (or DISCORD_APPLICATION_ID): Discord application ID.
- DISCORD_CLIENT_SECRET: OAuth client secret.
- DISCORD_SESSION_SECRET: HMAC secret for short-lived PKCE tickets.
- PUBLIC_BASE_URL: public HTTPS service URL.
- DISCORD_REDIRECT_URI: optional; defaults to PUBLIC_BASE_URL/auth/discord/callback.

No bot token is used or required.

## OAuth endpoints

- GET /auth/discord/authorize: returns a one-time Discord authorize URL; Android opens Discord directly, while the service only handles the HTTPS callback and token exchange.
- GET /auth/discord: legacy browser redirect for older clients.
- The flow requests openid identify sdk.social_layer_presence with PKCE.
- GET /auth/discord/callback: handles Discord's HTTPS callback and redirects a short-lived, PKCE-bound ticket to the Android app.
- POST /auth/discord/exchange: exchanges that ticket plus the app-held verifier for Discord access/refresh tokens and the user's profile.
- POST /auth/discord/refresh: rotates Discord OAuth tokens.

The app stores access and refresh tokens in Android encrypted storage. Playback activity is sent directly from the app to Discord's Social Layer Gateway; the broker does not receive track titles or playback events.

## Discord platform setup

The Discord application must have Social SDK / sdk.social_layer_presence authorization enabled. The registered HTTPS redirect must match DISCORD_REDIRECT_URI.
