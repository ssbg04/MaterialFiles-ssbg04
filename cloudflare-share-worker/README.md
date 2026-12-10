# MaterialFiles Cloudflare Share Relay

Lightweight Cloudflare Worker + Durable Object WebSocket tunnel that makes local Android share links accessible outside your Wi-Fi network without storing files in the cloud.

## Deploy (Free Tier)

```bash
cd cloudflare-share-worker
npm install
npx wrangler login
npx wrangler deploy
```

Copy the deployed URL (e.g. `https://materialfiles-share-relay.<subdomain>.workers.dev`) and paste it into **Manage access → Outside network (Cloudflare Worker URL)** in the Android app.
