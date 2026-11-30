import { createServer } from "node:http";
import { performance } from "node:perf_hooks";
import { WebSocket, WebSocketServer } from "ws";
import {
  MAX_BUFFERED_BYTES,
  MAX_PCM_BYTES,
  PCM_BYTES_PER_MS,
  PcmResampler,
  SESSION_MS,
  sessionUpdate,
  upstreamRequest,
} from "./protocol.mjs";

const LOCAL_URL = "http://127.0.0.1";
const TASKS = new Set(["translate", "transcribe"]);
const LANGUAGES = new Set(["auto", "en", "ja"]);
const MAX_SESSIONS = 32;
const READY_TIMEOUT_MS = 10_000;
const TRANSLATION_DRAIN_MS = 3000;
const ASR_DRAIN_MS = 8000;
const ASR_SILENCE_BYTES = 550 * PCM_BYTES_PER_MS;
const ASR_MAX_TURN_BYTES = 12_000 * PCM_BYTES_PER_MS;
const ASR_MIN_TURN_BYTES = 200 * PCM_BYTES_PER_MS;
const ASR_VOICE_RMS = 240;
const ASR_MAX_PENDING_TURNS = 64;
const MAX_HTTP_BODY = 512;
const PAIR_ATTEMPTS_PER_MINUTE = 20;

export function connectOpenAI(apiKey, task, account) {
  return new WebSocket(upstreamRequest(task).url, {
    headers: { Authorization: `Bearer ${apiKey}`, "OpenAI-Safety-Identifier": account },
    followRedirects: false,
    handshakeTimeout: READY_TIMEOUT_MS,
    perMessageDeflate: false,
    maxPayload: 128 * 1024,
  });
}

export function listenLoopback(server, port, onListening) {
  return server.listen(port, "127.0.0.1", onListening);
}

export function createRelay(state, { connect, diagnose = () => {}, sessionMs = SESSION_MS }) {
  const active = new Map();
  const clients = new WebSocketServer({ noServer: true, perMessageDeflate: false, maxPayload: MAX_PCM_BYTES });
  let pairWindow = 0;
  let pairAttempts = 0;
  const server = createServer({ requestTimeout: 10_000, headersTimeout: 5000, maxHeaderSize: 4096 }, (req, res) => {
    serveHttp(req, res).catch(() => respond(res, 503, { code: "connection" }));
  });
  server.maxConnections = 128;
  server.keepAliveTimeout = 5000;

  async function serveHttp(req, res) {
    if (req.url !== "/v1/pair") return respond(res, 404, { code: "config" });
    if (req.method === "DELETE") {
      const token = bearer(req);
      const account = state.authenticate(token);
      if (!account || !state.revoke(token)) return respond(res, 401, { code: "auth" });
      active.get(account)?.fail("auth");
      return respond(res, 204);
    }
    if (req.method !== "POST") return respond(res, 405, { code: "config" });
    if (!/^application\/json(?:\s*;|$)/i.test(req.headers["content-type"] ?? "")) {
      return respond(res, 415, { code: "config" });
    }
    if (Date.now() >= pairWindow) {
      pairWindow = Date.now() + 60_000;
      pairAttempts = 0;
    }
    if (++pairAttempts > PAIR_ATTEMPTS_PER_MINUTE) return respond(res, 429, { code: "quota" });
    req.setTimeout(5000, () => req.destroy());
    const body = await readSmallBody(req);
    if (body === null) return respond(res, 400, { code: "config" });
    const token = state.consumePairCode(body.code);
    if (!token) return respond(res, 401, { code: "auth" });
    const account = state.authenticate(token);
    if (account) active.get(account)?.fail("auth");
    return respond(res, 200, { token });
  }

  server.on("upgrade", (req, socket, head) => {
    const route = parseRoute(req.url);
    if (req.method !== "GET" || route?.pathname !== "/v1/stream") {
      socket.end("HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n");
      return;
    }
    clients.handleUpgrade(req, socket, head, (client) => {
      client.on("error", () => {});
      const task = route.searchParams.get("task");
      const language = route.searchParams.get("language");
      if ([...route.searchParams].length !== 2 || !TASKS.has(task) || !LANGUAGES.has(language)) {
        return rejectClient(client, "config");
      }
      const token = bearer(req);
      let account;
      let lease;
      try {
        account = state.authenticate(token);
        if (!account) return rejectClient(client, "auth");
        if (active.has(account) || active.size >= MAX_SESSIONS || state.remaining(account) <= 0) {
          return rejectClient(client, "quota");
        }
        lease = state.claim(account);
        if (!lease) return rejectClient(client, "quota");
        const upstream = connect(task, account);
        const session = new StreamSession({
          client, upstream, task, language, sessionMs,
          authError: () => {
            if (state.authenticate(token) !== account) return "auth";
            return state.renew(account, lease) ? null : "quota";
          },
          charge: (ms) => state.charge(account, ms),
          diagnose: (code) => diagnose(task, code),
          release: () => {
            active.delete(account);
            giveUpLease(account, lease);
          },
        });
        active.set(account, session);
      } catch {
        if (lease) giveUpLease(account, lease);
        diagnose(task, "connection");
        rejectClient(client, "connection");
      }
    });
  });

  function giveUpLease(account, lease) {
    try {
      state.release(account, lease);
    } catch {
      diagnose("relay", "connection");
    }
  }

  const maintenance = setInterval(() => {
    try {
      state.prune();
    } catch {
      diagnose("relay", "connection");
    }
  }, 60_000).unref();
  server.on("close", () => {
    clearInterval(maintenance);
    clients.close();
    for (const session of active.values()) session.fail("connection");
  });
  // HTTP does not own upgraded connections. Release them before waiting on server.close.
  server.shutdown = () => {
    for (const session of active.values()) session.fail("connection");
    for (const client of clients.clients) client.terminate();
    server.close();
  };
  return server;
}

function bearer(req) {
  return /^Bearer ([A-Za-z0-9_-]{43})$/i.exec(req.headers.authorization ?? "")?.[1] ?? "";
}

function parseRoute(value) {
  if (!value?.startsWith("/") || value.startsWith("//") || value.length > 160) return null;
  try {
    return new URL(value, LOCAL_URL);
  } catch {
    return null;
  }
}

function respond(res, status, body) {
  if (res.headersSent || res.destroyed) return;
  res.setHeader("Cache-Control", "no-store");
  res.setHeader("X-Content-Type-Options", "nosniff");
  if (body !== undefined) res.setHeader("Content-Type", "application/json");
  res.writeHead(status).end(body === undefined ? undefined : JSON.stringify(body));
}

function readSmallBody(req) {
  return new Promise((resolve) => {
    const chunks = [];
    let size = 0;
    req.on("data", (chunk) => {
      size += chunk.length;
      if (size <= MAX_HTTP_BODY) chunks.push(chunk);
    });
    req.on("error", () => resolve(null));
    req.on("aborted", () => resolve(null));
    req.on("end", () => {
      if (!req.complete || size > MAX_HTTP_BODY) return resolve(null);
      const value = parseJson(Buffer.concat(chunks));
      resolve(value && typeof value === "object" && !Array.isArray(value) ? value : null);
    });
  });
}

function parseJson(data) {
  try {
    return JSON.parse(data.toString("utf8"));
  } catch {
    return null;
  }
}

function pcmEnergy(pcm) {
  let sumSquares = 0;
  for (let offset = 0; offset < pcm.length; offset += 2) {
    const sample = pcm.readInt16LE(offset);
    sumSquares += sample * sample;
  }
  return sumSquares;
}

function rejectClient(client, code) {
  client.send(JSON.stringify({ type: "error", code }));
  client.close(1008);
}

class StreamSession {
  #client;
  #upstream;
  #task;
  #authError;
  #sessionMs;
  #charge;
  #diagnose;
  #release;
  #inputEvent;
  #resampler = new PcmResampler();
  #pending = new Set();
  #phase = "connecting";
  #readyAt;
  #sourceBytes = 0;
  #billedMs = 0;
  #alive = true;
  #sessionTimer;
  #authTimer;
  #heartbeat;
  #drainTimer;
  #asrTurnBytes = 0;
  #asrSilence = 0;
  #heardSpeech = false;
  #asrHasSignal = false;
  #awaitingAsrCommits = 0;

  constructor({ client, upstream, task, language, sessionMs, authError, charge, diagnose, release }) {
    this.#client = client;
    this.#upstream = upstream;
    this.#task = task;
    this.#authError = authError;
    this.#sessionMs = sessionMs;
    this.#charge = charge;
    this.#diagnose = diagnose;
    this.#release = release;
    this.#inputEvent = upstreamRequest(task).inputEvent;
    this.#sessionTimer = setTimeout(() => this.fail("connection"), READY_TIMEOUT_MS);
    this.#authTimer = setInterval(() => {
      try {
        const code = this.#authError();
        if (code) this.fail(code);
      } catch {
        this.fail("connection");
      }
    }, 1000);
    this.#heartbeat = setInterval(() => {
      if (!this.#alive) return this.fail("connection");
      this.#alive = false;
      client.ping();
    }, 15_000);
    client.on("pong", () => { this.#alive = true; });
    client.on("message", (data, binary) => this.#fromClient(data, binary));
    client.on("close", () => this.#dispose());
    client.on("error", () => this.fail("connection"));
    upstream.once("open", () => this.#sendUpstream(sessionUpdate(task, language)));
    upstream.on("message", (data, binary) => this.#fromUpstream(data, binary));
    upstream.on("error", () => this.fail("connection"));
    upstream.on("close", () => this.fail("upstream"));
    upstream.on("unexpected-response", (_request, response) => {
      response.destroy();
      const code = response.statusCode === 429 ? "quota"
        : [401, 403].includes(response.statusCode) ? "config" : "upstream";
      this.fail(code);
    });
  }

  #fromClient(data, binary) {
    if (this.#phase === "closed") return;
    if (this.#phase === "finishing") return;
    if (this.#phase !== "ready") return this.fail("config");
    if (!binary) {
      if (parseJson(data)?.type === "finish") this.#finish();
      else this.fail("config");
      return;
    }
    if (data.length === 0 || data.length > MAX_PCM_BYTES || data.length % 2 !== 0) {
      return this.fail("config");
    }
    if (!this.#acceptAudio(data.length, 1000)) return;
    this.#sendPcm(this.#resampler.push(data));
    if (this.#task === "transcribe" && this.#phase === "ready") this.#advanceAsrTurn(data);
  }

  #acceptAudio(size, burstMs) {
    const nextTotal = this.#sourceBytes + size;
    const duration = Math.ceil(nextTotal / PCM_BYTES_PER_MS);
    const elapsed = performance.now() - this.#readyAt;
    if (elapsed >= this.#sessionMs || duration > this.#sessionMs || duration > elapsed + burstMs) {
      this.fail("quota");
      return false;
    }
    if (duration > this.#billedMs) {
      try {
        if (!this.#charge(duration - this.#billedMs)) {
          this.fail("quota");
          return false;
        }
        this.#billedMs = duration;
      } catch {
        this.fail("connection");
        return false;
      }
    }
    this.#sourceBytes = nextTotal;
    return true;
  }

  #sendPcm(data) {
    if (data.length) this.#sendUpstream({ type: this.#inputEvent, audio: data.toString("base64") });
  }

  #fromUpstream(data, binary) {
    if (this.#phase === "closed") return;
    const event = binary ? null : parseJson(data);
    if (!event || typeof event.type !== "string") return this.fail("upstream");
    if (event.type === "error") {
      const code = event.error?.code;
      return this.fail(["insufficient_quota", "rate_limit_exceeded", "credit_balance_exhausted"].includes(code) ? "quota" : "upstream");
    }
    if (this.#phase === "connecting") {
      if (event.type === "session.updated") {
        this.#phase = "ready";
        this.#readyAt = performance.now();
        clearTimeout(this.#sessionTimer);
        this.#sessionTimer = setTimeout(() => this.fail("quota"), this.#sessionMs);
        this.#emit({ type: "ready" });
      }
      return;
    }
    if (this.#task === "translate") {
      if (event.type === "session.output_transcript.delta") this.#caption("delta", event.delta);
      if (event.type === "session.closed") {
        if (this.#phase === "finishing") this.#complete();
        else this.fail("upstream");
      }
    } else {
      this.#asrEvent(event);
    }
  }

  #advanceAsrTurn(pcm) {
    this.#asrTurnBytes += pcm.length;
    const energy = pcmEnergy(pcm);
    this.#asrHasSignal ||= energy > 0;
    if (energy >= (pcm.length / 2) * ASR_VOICE_RMS ** 2) {
      this.#heardSpeech = true;
      this.#asrSilence = 0;
    } else if (this.#heardSpeech) {
      this.#asrSilence += pcm.length;
    }
    if (this.#asrSilence >= ASR_SILENCE_BYTES || this.#asrTurnBytes >= ASR_MAX_TURN_BYTES) {
      this.#commitAsrTurn();
    }
  }

  #commitAsrTurn() {
    if (this.#asrTurnBytes === 0) return;
    if (!this.#asrHasSignal) {
      this.#resampler.finish();
      this.#asrTurnBytes = 0;
      if (this.#phase === "ready") this.#sendUpstream({ type: "input_audio_buffer.clear" });
      return;
    }
    if (this.#awaitingAsrCommits + this.#pending.size >= ASR_MAX_PENDING_TURNS) {
      return this.fail("upstream");
    }
    const pad = Math.max(0, ASR_MIN_TURN_BYTES - this.#asrTurnBytes);
    if (pad) {
      if (!this.#acceptAudio(pad, 1200)) return;
      this.#sendPcm(this.#resampler.push(Buffer.alloc(pad)));
    }
    this.#sendPcm(this.#resampler.finish());
    this.#asrTurnBytes = 0;
    this.#asrSilence = 0;
    this.#heardSpeech = false;
    this.#asrHasSignal = false;
    this.#awaitingAsrCommits += 1;
    this.#sendUpstream({ type: "input_audio_buffer.commit" });
  }

  #asrEvent(event) {
    const id = event.item_id;
    if (typeof id !== "string" || id.length < 1 || id.length > 128) return;
    switch (event.type) {
      case "input_audio_buffer.committed":
        if (this.#awaitingAsrCommits < 1 || this.#pending.has(id)) return this.fail("upstream");
        this.#awaitingAsrCommits -= 1;
        this.#pending.add(id);
        break;
      case "conversation.item.input_audio_transcription.delta":
        this.#caption("delta", event.delta, id);
        break;
      case "conversation.item.input_audio_transcription.completed":
        if (!this.#pending.delete(id)) return this.fail("upstream");
        this.#caption("final", event.transcript, id);
        break;
      case "conversation.item.input_audio_transcription.failed":
        return this.fail("upstream");
      default:
        return;
    }
    this.#completeAsrWhenDrained();
  }

  #completeAsrWhenDrained() {
    if (this.#phase === "finishing" && this.#awaitingAsrCommits === 0 && this.#pending.size === 0) {
      this.#complete();
    }
  }

  #caption(type, text, id) {
    if (typeof text !== "string" || text.length > 8192) return this.fail("upstream");
    if (type === "delta" && !text) return;
    this.#emit({ type, text, ...(id === undefined ? {} : { id }) });
  }

  #finish() {
    this.#phase = "finishing";
    const drainMs = this.#task === "translate" ? TRANSLATION_DRAIN_MS : ASR_DRAIN_MS;
    this.#drainTimer = setTimeout(() => this.fail("upstream"), drainMs);
    if (this.#task === "translate") {
      this.#sendPcm(this.#resampler.finish());
      this.#sendUpstream({ type: "session.close" });
      return;
    }
    this.#commitAsrTurn();
    this.#completeAsrWhenDrained();
  }

  #emit(message) {
    if (this.#client.readyState !== WebSocket.OPEN) return false;
    const payload = JSON.stringify(message);
    if (this.#client.bufferedAmount + Buffer.byteLength(payload) > MAX_BUFFERED_BYTES) {
      this.#dispose();
      this.#client.terminate();
      return false;
    }
    this.#client.send(payload);
    return true;
  }

  #sendUpstream(message) {
    if (this.#phase === "closed") return;
    const payload = JSON.stringify(message);
    if (this.#upstream.readyState !== WebSocket.OPEN ||
        this.#upstream.bufferedAmount + Buffer.byteLength(payload) > MAX_BUFFERED_BYTES) {
      return this.fail("connection");
    }
    this.#upstream.send(payload);
  }

  #complete() {
    this.#emit({ type: "closed" });
    this.#dispose();
    this.#client.close(1000);
  }

  fail(code) {
    if (this.#phase === "closed") return;
    this.#diagnose(code);
    this.#emit({ type: "error", code });
    this.#dispose();
    this.#client.close(code === "auth" || code === "quota" || code === "config" ? 1008 : 1011);
  }

  #dispose() {
    if (this.#phase === "closed") return;
    this.#phase = "closed";
    clearTimeout(this.#sessionTimer);
    clearInterval(this.#authTimer);
    clearInterval(this.#heartbeat);
    clearTimeout(this.#drainTimer);
    this.#upstream.terminate();
    this.#release();
  }
}
