import { once } from "node:events";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import assert from "node:assert/strict";
import { WebSocket, WebSocketServer } from "ws";
import { openState } from "../state.mjs";
import { createRelay, listenLoopback } from "../relay.mjs";
import { PcmResampler, upstreamRequest } from "../protocol.mjs";

function testState() {
  return openState(mkdtempSync(join(tmpdir(), "lt-relay-test-")));
}

function listen(server) {
  return new Promise((resolve) => listenLoopback(server, 0, () => {
    assert.equal(server.address().address, "127.0.0.1");
    resolve(server.address().port);
  }));
}

async function fixture(t, task, sessionMs) {
  const state = testState();
  const upstream = new WebSocketServer({ host: "127.0.0.1", port: 0 });
  await once(upstream, "listening");
  const service = createRelay(state, {
    sessionMs,
    connect: () => new WebSocket(`ws://127.0.0.1:${upstream.address().port}`),
  });
  const appSockets = new Set();
  t.after(() => {
    for (const socket of appSockets) socket.terminate();
    for (const socket of upstream.clients) socket.terminate();
    service.close();
    upstream.close();
    state.close();
  });
  const port = await listen(service);
  const base = `http://127.0.0.1:${port}`;
  const wsBase = `ws://127.0.0.1:${port}`;
  const upstreamMessages = [];
  upstream.on("connection", (socket) => {
    socket.on("message", (data) => {
      const message = JSON.parse(data);
      upstreamMessages.push(message);
      if (message.type === "session.update") send(socket, { type: "session.updated", session: message.session });
    });
    send(socket, { type: "session.created" });
  });
  const pairCode = state.issuePairCode("tester");
  const response = await fetch(`${base}/v1/pair`, {
    method: "POST",
    body: JSON.stringify({ code: pairCode }),
    headers: { "Content-Type": "application/json" },
  });
  assert.equal(response.status, 200);
  assert.equal(response.headers.get("cache-control"), "no-store");
  const { token } = await response.json();
  function client(auth = token, query = `task=${task}&language=ja`) {
    const socket = new WebSocket(`${wsBase}/v1/stream?${query}`, {
      headers: { Authorization: `Bearer ${auth}` },
    });
    appSockets.add(socket);
    const pending = [];
    let listener;
    socket.on("message", (data) => {
      pending.push(JSON.parse(data));
      listener?.();
    });
    return {
      socket,
      read: async () => {
        if (!pending.length) await new Promise((resolve) => { listener = resolve; });
        return pending.shift();
      },
    };
  }
  return { base, state, upstream, upstreamMessages, token, client };
}

function send(socket, message) {
  socket.send(JSON.stringify(message));
}

test("pair codes are one-time and expire, and session tokens can be revoked", () => {
  const state = testState();
  try {
    const now = Date.UTC(2026, 10, 30);
    const code = state.issuePairCode("tester", now);
    assert.equal(state.consumePairCode(code, now + 600_001), null);
    const next = state.issuePairCode("tester", now);
    const token = state.consumePairCode(next, now);
    assert.ok(token);
    assert.equal(state.consumePairCode(next, now), null);
    assert.ok(state.authenticate(token, now));
    state.revoke(token);
    assert.equal(state.authenticate(token, now), null);
    const second = state.consumePairCode(state.issuePairCode("tester", now), now);
    assert.equal(state.authenticate(second, now + 30 * 86_400_000), null);
  } finally {
    state.close();
  }
});

test("daily usage is retained on reopen and rolls over at UTC midnight", () => {
  const dir = mkdtempSync(join(tmpdir(), "lt-relay-test-"));
  let state = openState(dir);
  const now = Date.UTC(2026, 10, 30);
  const account = state.authenticate(state.consumePairCode(state.issuePairCode("tester", now), now), now);
  assert.equal(state.charge(account, 3_599_000, now), true);
  state.close();
  state = openState(dir);
  try {
    assert.equal(state.charge(account, 1001, now), false);
    assert.equal(state.charge(account, 1000, now), true);
    assert.equal(state.charge(account, 1000, now + 86_400_000), true);
  } finally {
    state.close();
  }
});

test("the streaming resampler converts 16 kHz mono PCM16 to 24 kHz across odd sample counts", () => {
  const pcm = Buffer.alloc(8);
  for (const [index, value] of [0, 300, 600, 900].entries()) pcm.writeInt16LE(value, index * 2);
  const resampler = new PcmResampler();
  const result = Buffer.concat([resampler.push(pcm.subarray(0, 2)), resampler.push(pcm.subarray(2)), resampler.finish()]);
  assert.equal(result.length, 12);
  assert.deepEqual([0, 2, 4, 6, 8, 10].map((offset) => result.readInt16LE(offset)), [0, 200, 400, 600, 800, 900]);
});

test("the OpenAI connection is fixed to the official endpoint for each mode", () => {
  assert.equal(upstreamRequest("translate").url, "wss://api.openai.com/v1/realtime/translations?model=gpt-realtime-translate");
  assert.equal(upstreamRequest("transcribe").url, "wss://api.openai.com/v1/realtime?intent=transcription");
});

test("translation streams 24 kHz Korean captions and drains final deltas on finish", { timeout: 4000 }, async (t) => {
  const relay = await fixture(t, "translate");
  const app = relay.client();
  assert.deepEqual(await app.read(), { type: "ready" });
  const upstream = [...relay.upstream.clients][0];
  const sourceFrames = [];
  const closed = once(upstream, "replies-sent");
  upstream.on("message", (data) => {
    const message = JSON.parse(data);
    if (message.type === "session.input_audio_buffer.append") sourceFrames.push(Buffer.from(message.audio, "base64"));
    if (message.type !== "session.close") return;
    send(upstream, { type: "session.output_audio.delta", delta: "AAAA" });
    send(upstream, { type: "session.output_transcript.delta", delta: "안녕하세요" });
    send(upstream, { type: "session.closed" });
    upstream.emit("replies-sent");
  });
  assert.equal(relay.upstreamMessages[0].session.audio.output.language, "ko");
  app.socket.send(Buffer.alloc(6400));
  send(app.socket, { type: "finish" });
  await closed;
  assert.equal(Buffer.concat(sourceFrames).length, 9600);
  assert.deepEqual(await app.read(), { type: "delta", text: "안녕하세요" });
  assert.deepEqual(await app.read(), { type: "closed" });
});

test("recognition keeps source language and returns ID-tagged partial and complete transcripts", { timeout: 4000 }, async (t) => {
  const relay = await fixture(t, "transcribe");
  const app = relay.client();
  assert.deepEqual(await app.read(), { type: "ready" });
  const config = relay.upstreamMessages[0].session;
  assert.equal(config.type, "transcription");
  assert.equal(config.audio.input.transcription.language, "ja");
  assert.equal(config.audio.input.transcription.model, "gpt-live-transcribe");
  assert.equal(config.audio.input.turn_detection, null);
  assert.equal(config.audio.input.format.rate, 24000);
  const upstream = [...relay.upstream.clients][0];
  upstream.on("message", (data) => {
    const message = JSON.parse(data);
    if (message.type !== "input_audio_buffer.commit") return;
    const audioBytes = relay.upstreamMessages
      .filter((event) => event.type === "input_audio_buffer.append")
      .reduce((total, event) => total + Buffer.from(event.audio, "base64").length, 0);
    assert.equal(audioBytes, 9600);
    send(upstream, { type: "input_audio_buffer.committed", item_id: "item-1" });
    send(upstream, { type: "conversation.item.input_audio_transcription.delta", item_id: "item-1", delta: "こ" });
    send(upstream, { type: "conversation.item.input_audio_transcription.completed", item_id: "item-1", transcript: "こんにちは" });
  });
  const speech = Buffer.alloc(6400);
  speech.writeInt16LE(900, 0);
  app.socket.send(speech);
  send(app.socket, { type: "finish" });
  assert.deepEqual(await app.read(), { type: "delta", text: "こ", id: "item-1" });
  assert.deepEqual(await app.read(), { type: "final", text: "こんにちは", id: "item-1" });
  assert.deepEqual(await app.read(), { type: "closed" });
});

test("a second stream and a revoked credential cannot access the account relay", { timeout: 4000 }, async (t) => {
  const relay = await fixture(t, "translate");
  const first = relay.client();
  assert.deepEqual(await first.read(), { type: "ready" });
  const second = relay.client();
  assert.deepEqual(await second.read(), { type: "error", code: "quota" });
  const upstreamClosed = once([...relay.upstream.clients][0], 'close');
  const response = await fetch(relay.base + "/v1/pair", {
    method: "DELETE",
    headers: { Authorization: `Bearer ${relay.token}` },
  });
  assert.equal(response.status, 204);
  assert.deepEqual(await first.read(), { type: "error", code: "auth" });
  await upstreamClosed;
  const third = relay.client();
  assert.deepEqual(await third.read(), { type: "error", code: "auth" });
});

test("invalid PCM frames are rejected before forwarding to OpenAI", { timeout: 4000 }, async (t) => {
  const relay = await fixture(t, "translate");
  const app = relay.client();
  assert.deepEqual(await app.read(), { type: "ready" });
  app.socket.send(Buffer.alloc(3));
  assert.deepEqual(await app.read(), { type: "error", code: "config" });
  assert.deepEqual(relay.upstreamMessages.map((message) => message.type), ["session.update"]);
});

test("the same account cannot hold leases across two connections to the state store", () => {
  const directory = mkdtempSync(join(tmpdir(), "lt-relay-test-"));
  const first = openState(directory);
  const second = openState(directory);
  const now = Date.UTC(2026, 10, 30);
  try {
    const account = first.authenticate(first.consumePairCode(first.issuePairCode("tester", now), now), now);
    const claim = first.claim(account, now);
    assert.ok(claim);
    assert.equal(second.claim(account, now), null);
    assert.equal(first.renew(account, claim, now + 1000), true);
    assert.equal(second.claim(account, now + 5000), null);
    const replacement = second.claim(account, now + 6000);
    assert.ok(replacement);
    assert.equal(first.renew(account, claim, now + 6000), false);
    first.release(account, claim);
    assert.equal(first.claim(account, now + 6000), null);
    second.release(account, replacement);
    assert.ok(first.claim(account, now + 6000));
  } finally {
    first.close();
    second.close();
  }
});

test("the session deadline expires during silence without another audio frame", { timeout: 2000 }, async (t) => {
  const relay = await fixture(t, "translate", 80);
  const app = relay.client();
  assert.deepEqual(await app.read(), { type: "ready" });
  assert.deepEqual(await app.read(), { type: "error", code: "quota" });
  assert.equal(relay.upstreamMessages.some((event) => event.type === "session.input_audio_buffer.append"), false);
});

test("recognition does not close while a late tail commit and prior final are pending", { timeout: 4500 }, async (t) => {
  const relay = await fixture(t, "transcribe");
  const app = relay.client();
  assert.deepEqual(await app.read(), { type: "ready" });
  const upstream = [...relay.upstream.clients][0];
  let commits = 0;
  upstream.on("message", (data) => {
    if (JSON.parse(data).type !== "input_audio_buffer.commit") return;
    if (++commits === 1) {
      send(upstream, { type: "input_audio_buffer.committed", item_id: "earlier" });
      return;
    }
    setTimeout(() => {
      send(upstream, { type: "input_audio_buffer.committed", item_id: "tail" });
      send(upstream, { type: "conversation.item.input_audio_transcription.completed", item_id: "tail", transcript: "the last words" });
      send(upstream, { type: "conversation.item.input_audio_transcription.completed", item_id: "earlier", transcript: "an earlier line" });
    }, 1600);
  });
  const speech = Buffer.alloc(6400);
  for (let offset = 0; offset < speech.length; offset += 2) speech.writeInt16LE(1000, offset);
  app.socket.send(speech);
  for (let index = 0; index < 3; index++) app.socket.send(Buffer.alloc(6400));
  app.socket.send(speech);
  send(app.socket, { type: "finish" });
  assert.deepEqual(await app.read(), { type: "final", id: "tail", text: "the last words" });
  assert.deepEqual(await app.read(), { type: "final", id: "earlier", text: "an earlier line" });
  assert.deepEqual(await app.read(), { type: "closed" });
});

test("recognition can finish without committing when no source audio was sent", { timeout: 3000 }, async (t) => {
  const relay = await fixture(t, "transcribe");
  const app = relay.client();
  assert.deepEqual(await app.read(), { type: "ready" });
  send(app.socket, { type: "finish" });
  assert.deepEqual(await app.read(), { type: "closed" });
  assert.deepEqual(relay.upstreamMessages.map((message) => message.type), ["session.update"]);
});

test("pairing a new credential immediately closes the previous device stream", { timeout: 3000 }, async (t) => {
  const relay = await fixture(t, "translate");
  const first = relay.client();
  assert.deepEqual(await first.read(), { type: "ready" });
  const upstreamClosed = once([...relay.upstream.clients][0], "close");
  const response = await fetch(relay.base + "/v1/pair", {
    method: "POST",
    body: JSON.stringify({ code: relay.state.issuePairCode("tester") }),
    headers: { "Content-Type": "application/json" },
  });
  assert.equal(response.status, 200);
  assert.deepEqual(await first.read(), { type: "error", code: "auth" });
  await upstreamClosed;
  const replacement = relay.client((await response.json()).token);
  assert.deepEqual(await replacement.read(), { type: "ready" });
});

test("protected-silent PCM does not create a transcription turn", { timeout: 2200 }, async (t) => {
  const relay = await fixture(t, "transcribe");
  const app = relay.client();
  assert.deepEqual(await app.read(), { type: "ready" });
  app.socket.send(Buffer.alloc(6400));
  send(app.socket, { type: "finish" });
  assert.deepEqual(await app.read(), { type: "closed" });
  assert.equal(relay.upstreamMessages.some((event) => event.type === "input_audio_buffer.commit"), false);
});
