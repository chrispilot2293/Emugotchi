/**
 * Emugotchi Experimental Online Room Relay (Cloudflare Workers + Durable Objects)
 *
 * Ephemeral 2-peer WebSocket room relay for testing Online App-to-App Multiplayer.
 * All frames are end-to-end AES-256-GCM encrypted by the Android clients using the
 * shared 6-character room code; this worker only forwards opaque binary WebSocket frames.
 *
 * Endpoint pattern: wss://<your-worker>.workers.dev/room/<ROOM_CODE>
 */
export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const match = url.pathname.match(/^\/room\/([A-Z0-9]{4,12})$/i);
    const roomCode = (match ? match[1] : url.searchParams.get("room") || "").toUpperCase();
    if (!roomCode || roomCode.length < 4) {
      return new Response("Emugotchi Relay OK — connect via WebSocket to /room/<CODE>", { status: 200 });
    }
    const id = env.ROOMS.idFromName(roomCode);
    return env.ROOMS.get(id).fetch(request);
  },
};

export class RoomDurableObject {
  constructor(state) {
    this.state = state;
    this.sockets = new Set();
  }

  async fetch(request) {
    if (request.headers.get("Upgrade") !== "websocket") {
      return new Response("Expected WebSocket upgrade", { status: 426 });
    }
    if (this.sockets.size >= 2) {
      return new Response("Room full (max 2 handhelds)", { status: 409 });
    }
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    server.accept();
    this.sockets.add(server);

    server.addEventListener("message", (evt) => {
      for (const peer of this.sockets) {
        if (peer !== server && peer.readyState === 1) {
          try {
            peer.send(evt.data);
          } catch (_) {}
        }
      }
    });

    const cleanup = () => this.sockets.delete(server);
    server.addEventListener("close", cleanup);
    server.addEventListener("error", cleanup);

    return new Response(null, { status: 101, webSocket: client });
  }
}
