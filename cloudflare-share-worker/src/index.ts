import { DurableObject } from "cloudflare:workers";

export interface Env {
  SHARE_RELAY: DurableObjectNamespace<ShareRelayDO>;
  ASSETS: Fetcher;
}

const GITHUB_LATEST_RELEASE_URL =
  "https://api.github.com/repos/ssbg04/MaterialFiles-ssbg04/releases/latest";

interface RelayResponseMessage {
  type: "http_response";
  id: string;
  status: number;
  headers: Record<string, string>;
  bodyBase64: string;
}

interface PendingRequest {
  resolve: (res: Response) => void;
  timeoutId: ReturnType<typeof setTimeout>;
}

const REQUEST_TIMEOUT_MS = 25_000;

/**
 * Per-share-token Durable Object coordinating the Android host WebSocket tunnel and
 * external browser HTTP requests without storing user files in the cloud.
 */
export class ShareRelayDO extends DurableObject<Env> {
  private pending = new Map<string, PendingRequest>();

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);

    // Host Android device attaches via WebSocket: /host/<token>?hostKey=<secret>
    if (url.pathname.startsWith("/host/")) {
      if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
        return new Response("Expected WebSocket upgrade", { status: 426 });
      }
      const hostKey = url.searchParams.get("hostKey") ?? "";
      if (hostKey.length < 16) {
        return new Response("Missing or invalid hostKey", { status: 401 });
      }
      const storedKey = await this.ctx.storage.get<string>("hostKey");
      if (storedKey && storedKey !== hostKey) {
        return new Response("Forbidden hostKey", { status: 403 });
      }
      if (!storedKey) {
        await this.ctx.storage.put("hostKey", hostKey);
      }

      // Close any stale host socket before accepting the new one.
      for (const existing of this.ctx.getWebSockets("host")) {
        try {
          existing.close(1000, "Replaced by newer host connection");
        } catch {
          // Ignore close errors.
        }
      }

      const pair = new WebSocketPair();
      const [client, server] = Object.values(pair);
      this.ctx.acceptWebSocket(server, ["host"]);
      return new Response(null, { status: 101, webSocket: client });
    }

    // External viewer/commenter/editor HTTP request: /s/<token>...
    const hostSockets = this.ctx.getWebSockets("host");
    if (hostSockets.length === 0) {
      return new Response(
        `<!doctype html><html lang="en"><head><meta charset="utf-8"/><meta name="viewport" content="width=device-width,initial-scale=1"/><title>Device Offline • Filetalino</title><style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;padding:20px;font-family:system-ui,-apple-system,sans-serif;background:#0c1018;color:#e6edf7;background-image:radial-gradient(circle at 20% 20%,rgba(180,197,228,.22),transparent 45%),radial-gradient(circle at 80% 80%,rgba(56,189,248,.14),transparent 45%)}.card{max-width:420px;width:100%;padding:28px;border-radius:28px;background:rgba(30,36,48,.72);backdrop-filter:blur(28px);-webkit-backdrop-filter:blur(28px);border:1px solid rgba(255,255,255,.16);text-align:center;box-shadow:0 24px 60px rgba(0,0,0,.45)}.badge{display:inline-block;padding:5px 12px;border-radius:999px;background:rgba(248,113,113,.16);color:#fca5a5;font-size:12px;font-weight:600;margin-bottom:14px}h2{margin:0 0 8px;font-size:22px}p{margin:0 0 20px;color:#94a3b8;font-size:14px;line-height:1.5}a{display:inline-block;padding:11px 20px;border-radius:14px;background:#b4c5e4;color:#18202c;font-weight:650;font-size:14px;text-decoration:none}</style></head><body><div class="card"><div class="badge">Offline</div><h2>Host device is offline</h2><p>The phone sharing this link is currently offline or stopped sharing. Ask the owner to open Filetalino or try again shortly.</p><a href="javascript:location.reload()">Retry connection</a></div></body></html>`,
        { status: 503, headers: { "Content-Type": "text/html; charset=utf-8" } }
      );
    }

    const hostSocket = hostSockets[hostSockets.length - 1];
    const rawBody =
      request.method === "GET" || request.method === "HEAD"
        ? new Uint8Array(0)
        : new Uint8Array(await request.arrayBuffer());

    const headersObj: Record<string, string> = {};
    request.headers.forEach((value, key) => {
      const lower = key.toLowerCase();
      if (
        lower === "cookie" ||
        lower === "content-type" ||
        lower === "x-filename" ||
        lower === "range"
      ) {
        headersObj[lower] = value;
      }
    });

    const clientSentRange = request.headers.has("Range");
    const firstResp = await this.forwardToHost(hostSocket, request, url, headersObj, rawBody);

    // Stream remaining Range slices transparently when browser requested a full file download (>4 MB)
    // and host returned an initial 206 Partial Content slice.
    if (!clientSentRange && firstResp.status === 206 && request.method === "GET") {
      const cr = firstResp.headers.get("Content-Range") ?? "";
      const m = cr.match(/^bytes\s+0-(\d+)\/(\d+)$/i);
      if (m) {
        const firstEnd = Number(m[1]);
        const totalSize = Number(m[2]);
        if (totalSize > firstEnd + 1) {
          const firstChunk = new Uint8Array(await firstResp.arrayBuffer());
          const outHeaders = new Headers(firstResp.headers);
          outHeaders.delete("Content-Range");
          outHeaders.set("Content-Length", String(totalSize));
          const doSelf = this;
          const stream = new ReadableStream<Uint8Array>({
            async start(controller) {
              controller.enqueue(firstChunk);
              let nextStart = firstEnd + 1;
              while (nextStart < totalSize) {
                const nextEnd = Math.min(nextStart + 4 * 1024 * 1024 - 1, totalSize - 1);
                const sock = doSelf.ctx.getWebSockets("host").at(-1);
                if (!sock) {
                  controller.error(new Error("Host disconnected"));
                  return;
                }
                const rangeHeaders = { ...headersObj, range: `bytes=${nextStart}-${nextEnd}` };
                const sliceResp = await doSelf.forwardToHost(
                  sock,
                  request,
                  url,
                  rangeHeaders,
                  new Uint8Array(0)
                );
                if (sliceResp.status !== 206 && sliceResp.status !== 200) {
                  controller.error(new Error(`Unexpected slice status ${sliceResp.status}`));
                  return;
                }
                const chunk = new Uint8Array(await sliceResp.arrayBuffer());
                if (chunk.byteLength === 0) break;
                controller.enqueue(chunk);
                nextStart += chunk.byteLength;
              }
              controller.close();
            },
          });
          return new Response(stream, { status: 200, headers: outHeaders });
        }
      }
    }

    return firstResp;
  }

  private forwardToHost(
    hostSocket: WebSocket,
    request: Request,
    url: URL,
    headersObj: Record<string, string>,
    rawBody: Uint8Array
  ): Promise<Response> {
    const requestId = crypto.randomUUID();
    const payload = JSON.stringify({
      type: "http_request",
      id: requestId,
      method: request.method,
      path: url.pathname,
      query: url.search.startsWith("?") ? url.search.slice(1) : "",
      headers: headersObj,
      bodyBase64: bytesToBase64(rawBody),
    });

    return new Promise<Response>((resolve) => {
      const timeoutId = setTimeout(() => {
        this.pending.delete(requestId);
        resolve(new Response("Host device timed out", { status: 504 }));
      }, REQUEST_TIMEOUT_MS);

      this.pending.set(requestId, { resolve, timeoutId });
      try {
        hostSocket.send(payload);
      } catch {
        clearTimeout(timeoutId);
        this.pending.delete(requestId);
        resolve(new Response("Host connection lost", { status: 502 }));
      }
    });
  }

  async webSocketMessage(_ws: WebSocket, message: string | ArrayBuffer): Promise<void> {
    if (typeof message !== "string") return;
    let parsed: RelayResponseMessage;
    try {
      parsed = JSON.parse(message) as RelayResponseMessage;
    } catch {
      return;
    }
    if (parsed.type !== "http_response" || !parsed.id) return;
    const entry = this.pending.get(parsed.id);
    if (!entry) return;
    clearTimeout(entry.timeoutId);
    this.pending.delete(parsed.id);

    const headers = new Headers();
    for (const [k, v] of Object.entries(parsed.headers ?? {})) {
      headers.set(k, v);
    }
    const bodyBytes = base64ToBytes(parsed.bodyBase64 ?? "");
    entry.resolve(new Response(bodyBytes, { status: parsed.status || 200, headers }));
  }

  async webSocketClose(ws: WebSocket): Promise<void> {
    try {
      ws.close();
    } catch {
      // Ignore close errors if already closed.
    }
    this.failAllPending("Host disconnected", 503);
  }

  async webSocketError(ws: WebSocket): Promise<void> {
    try {
      ws.close(1011, "WebSocket error");
    } catch {
      // Ignore close errors.
    }
    this.failAllPending("Host connection error", 502);
  }

  private failAllPending(message: string, status: number): void {
    for (const [id, entry] of this.pending.entries()) {
      clearTimeout(entry.timeoutId);
      entry.resolve(new Response(message, { status }));
      this.pending.delete(id);
    }
  }
}

function bytesToBase64(bytes: Uint8Array): string {
  let binary = "";
  const chunkSize = 0x8000;
  for (let i = 0; i < bytes.length; i += chunkSize) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunkSize));
  }
  return btoa(binary);
}

function base64ToBytes(b64: string): Uint8Array {
  if (!b64) return new Uint8Array(0);
  const binary = atob(b64);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    if (url.pathname === "/healthz") {
      return Response.json({ ok: true });
    }
    if (url.pathname === "/api/release") {
      return handleLatestRelease();
    }
    const match = url.pathname.match(/^\/(host|s)\/([A-Za-z0-9_-]{8,64})(\/|$)/);
    if (match) {
      const token = match[2];
      const stub = env.SHARE_RELAY.getByName(token);
      return stub.fetch(request);
    }
    if (env.ASSETS) {
      return env.ASSETS.fetch(request);
    }
    return new Response("Not Found", { status: 404 });
  },
};

async function handleLatestRelease(): Promise<Response> {
  try {
    const upstream = await fetch(GITHUB_LATEST_RELEASE_URL, {
      headers: {
        Accept: "application/vnd.github+json",
        "User-Agent": "Filetalino-Web",
      },
      cf: {
        cacheTtl: 300,
        cacheEverything: true,
      },
    });
    if (!upstream.ok) {
      return Response.json(
        { error: "Upstream release check failed", status: upstream.status },
        { status: upstream.status }
      );
    }
    const data = await upstream.json();
    return Response.json(data, {
      headers: {
        "Cache-Control": "public, max-age=300",
        "Access-Control-Allow-Origin": "*",
      },
    });
  } catch {
    return Response.json({ error: "Failed to fetch release" }, { status: 502 });
  }
}
