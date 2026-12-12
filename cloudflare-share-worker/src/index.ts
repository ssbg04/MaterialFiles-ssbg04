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
        "<!doctype html><html><body style='font-family:system-ui;background:#12151c;color:#e5e7eb;display:flex;align-items:center;justify-content:center;height:100vh;margin:0'><div><h2>Device Offline</h2><p>The host phone is not currently sharing this link.</p></div></body></html>",
        { status: 503, headers: { "Content-Type": "text/html; charset=utf-8" } }
      );
    }

    const hostSocket = hostSockets[hostSockets.length - 1];
    const requestId = crypto.randomUUID();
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
