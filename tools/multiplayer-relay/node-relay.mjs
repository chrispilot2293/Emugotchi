#!/usr/bin/env node
/**
 * Emugotchi Experimental Self-Hostable Node.js WebSocket Relay (zero external deps, Node 22+)
 * Run locally or on any VPS: `node tools/multiplayer-relay/node-relay.mjs 8787`
 * Then enter `ws://<host>:8787` in Emugotchi -> Link -> Online (Experimental).
 */
import http from "node:http";
import crypto from "node:crypto";

const PORT = Number(process.argv[2] || process.env.PORT || 8787);
const rooms = new Map(); // roomCode -> Set<Socket>

function sendWsFrame(sock, opcode, payload) {
  const len = payload.length;
  let hdr;
  if (len <= 125) {
    hdr = Buffer.from([0x80 | opcode, len]);
  } else if (len <= 65535) {
    hdr = Buffer.alloc(4);
    hdr[0] = 0x80 | opcode;
    hdr[1] = 126;
    hdr.writeUInt16BE(len, 2);
  } else {
    hdr = Buffer.alloc(10);
    hdr[0] = 0x80 | opcode;
    hdr[1] = 127;
    hdr.writeBigUInt64BE(BigInt(len), 2);
  }
  try {
    sock.write(Buffer.concat([hdr, payload]));
  } catch (_) {}
}

const server = http.createServer((req, res) => {
  res.writeHead(200, { "Content-Type": "text/plain" });
  res.end("Emugotchi Experimental Relay running\n");
});

server.on("upgrade", (req, socket) => {
  const url = new URL(req.url || "/", `http://${req.headers.host || "localhost"}`);
  const match = url.pathname.match(/^\/room\/([A-Z0-9]{4,12})$/i);
  const roomCode = (match ? match[1] : url.searchParams.get("room") || "").toUpperCase();
  const key = req.headers["sec-websocket-key"];
  if (!roomCode || !key) {
    socket.end("HTTP/1.1 400 Bad Request\r\n\r\n");
    return;
  }
  let peers = rooms.get(roomCode);
  if (!peers) {
    peers = new Set();
    rooms.set(roomCode, peers);
  }
  if (peers.size >= 2) {
    socket.end("HTTP/1.1 409 Conflict\r\n\r\n");
    return;
  }
  const accept = crypto
    .createHash("sha1")
    .update(key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
    .digest("base64");
  socket.write(
    "HTTP/1.1 101 Switching Protocols\r\n" +
      "Upgrade: websocket\r\n" +
      "Connection: Upgrade\r\n" +
      `Sec-WebSocket-Accept: ${accept}\r\n\r\n`
  );
  socket.setNoDelay(true);
  peers.add(socket);

  let buf = Buffer.alloc(0);
  socket.on("data", (chunk) => {
    buf = Buffer.concat([buf, chunk]);
    while (buf.length >= 2) {
      const opcode = buf[0] & 0x0f;
      const masked = (buf[1] & 0x80) !== 0;
      let len = buf[1] & 0x7f;
      let offset = 2;
      if (len === 126) {
        if (buf.length < 4) return;
        len = buf.readUInt16BE(2);
        offset = 4;
      } else if (len === 127) {
        if (buf.length < 10) return;
        len = Number(buf.readBigUInt64BE(2));
        offset = 10;
      }
      const maskLen = masked ? 4 : 0;
      if (buf.length < offset + maskLen + len) return;
      const payload = Buffer.allocUnsafe(len);
      if (masked) {
        const mask = buf.subarray(offset, offset + 4);
        const src = buf.subarray(offset + 4, offset + 4 + len);
        for (let i = 0; i < len; i++) payload[i] = src[i] ^ mask[i & 3];
      } else {
        buf.copy(payload, 0, offset, offset + len);
      }
      buf = buf.subarray(offset + maskLen + len);
      if (opcode === 0x08) {
        socket.end();
        return;
      } else if (opcode === 0x09) {
        sendWsFrame(socket, 0x0a, payload);
      } else if (opcode === 0x02) {
        for (const other of peers) {
          if (other !== socket && !other.destroyed) {
            sendWsFrame(other, 0x02, payload);
          }
        }
      }
    }
  });

  const cleanup = () => {
    peers.delete(socket);
    if (peers.size === 0) rooms.delete(roomCode);
  };
  socket.on("close", cleanup);
  socket.on("error", cleanup);
});

server.listen(PORT, () => {
  console.log(`Emugotchi experimental relay listening on ws://0.0.0.0:${PORT}`);
});
