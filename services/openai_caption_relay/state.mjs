import { createHash, randomBytes } from "node:crypto";
import { chmodSync, closeSync, lstatSync, mkdirSync, openSync } from "node:fs";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";

const PAIR_TTL_MS = 10 * 60_000;
const TOKEN_TTL_MS = 30 * 86_400_000;
const DAILY_MS = 60 * 60_000;
const LEASE_MS = 5000;
const CODE_FORMAT = /^[A-Za-z0-9_-]{16}$/;
const TOKEN_FORMAT = /^[A-Za-z0-9_-]{43}$/;
const hash = (purpose, value) => createHash("sha256").update(`${purpose}:${value}`).digest("hex");
const utcDay = (now) => Math.floor(now / 86_400_000);

function accountHash(account) {
  if (!/^[A-Za-z0-9_.@-]{1,80}$/.test(account)) throw new Error("Invalid account ID");
  return hash("account", account);
}

export function openState(directory) {
  mkdirSync(directory, { recursive: true, mode: 0o700 });
  const directoryStatus = lstatSync(directory);
  if (!directoryStatus.isDirectory() || (process.platform !== "win32" && (directoryStatus.mode & 0o077))) {
    throw new Error("Relay state directory must be private");
  }
  const file = join(directory, "relay.sqlite");
  try {
    closeSync(openSync(file, "wx", 0o600));
  } catch (error) {
    if (error.code !== "EEXIST") throw error;
  }
  if (!lstatSync(file).isFile()) throw new Error("Relay state must be a regular file");
  if (process.platform !== "win32") chmodSync(file, 0o600);
  const db = new DatabaseSync(file);
  db.exec(`
    PRAGMA busy_timeout = 2500;
    PRAGMA journal_mode = WAL;
    CREATE TABLE IF NOT EXISTS pairing (
      account TEXT PRIMARY KEY,
      digest TEXT NOT NULL UNIQUE,
      expires_at INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS credentials (
      account TEXT PRIMARY KEY,
      digest TEXT NOT NULL UNIQUE,
      expires_at INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS leases (
      account TEXT PRIMARY KEY,
      lease TEXT NOT NULL,
      expires_at INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS usage (
      account TEXT NOT NULL,
      day INTEGER NOT NULL,
      milliseconds INTEGER NOT NULL,
      PRIMARY KEY (account, day)
    );
  `);
  const savePair = db.prepare(`
    INSERT INTO pairing VALUES (?, ?, ?)
    ON CONFLICT(account) DO UPDATE SET digest=excluded.digest, expires_at=excluded.expires_at
  `);
  const consumePair = db.prepare("DELETE FROM pairing WHERE digest = ? AND expires_at > ? RETURNING account");
  const saveToken = db.prepare(`
    INSERT INTO credentials VALUES (?, ?, ?)
    ON CONFLICT(account) DO UPDATE SET digest=excluded.digest, expires_at=excluded.expires_at
  `);
  const findToken = db.prepare("SELECT account FROM credentials WHERE digest = ? AND expires_at > ?");
  const revokeToken = db.prepare("DELETE FROM credentials WHERE digest = ?");
  const revokeAccountToken = db.prepare("DELETE FROM credentials WHERE account = ?");
  const revokeAccountPair = db.prepare("DELETE FROM pairing WHERE account = ?");
  const prunePairing = db.prepare("DELETE FROM pairing WHERE expires_at <= ?");
  const pruneCredentials = db.prepare("DELETE FROM credentials WHERE expires_at <= ?");
  const pruneUsage = db.prepare("DELETE FROM usage WHERE day < ?");
  const pruneLeases = db.prepare("DELETE FROM leases WHERE expires_at <= ?");
  const claimLease = db.prepare(`
    INSERT INTO leases VALUES (?, ?, ?)
    ON CONFLICT(account) DO UPDATE SET lease=excluded.lease, expires_at=excluded.expires_at
    WHERE expires_at <= ?
  `);
  const renewLease = db.prepare("UPDATE leases SET expires_at = ? WHERE account = ? AND lease = ? AND expires_at > ?");
  const releaseLease = db.prepare("DELETE FROM leases WHERE account = ? AND lease = ?");
  const usage = db.prepare("SELECT milliseconds FROM usage WHERE account = ? AND day = ?");
  const addUsage = db.prepare(`
    INSERT INTO usage VALUES (?, ?, ?)
    ON CONFLICT(account, day) DO UPDATE SET milliseconds = milliseconds + excluded.milliseconds
    WHERE milliseconds + excluded.milliseconds <= ?
  `);
  function transaction(operation) {
    db.exec("BEGIN IMMEDIATE");
    try {
      const result = operation();
      db.exec("COMMIT");
      return result;
    } catch (error) {
      db.exec("ROLLBACK");
      throw error;
    }
  }
  return {
    issuePairCode(account, now = Date.now()) {
      const code = randomBytes(12).toString("base64url");
      prunePairing.run(now);
      savePair.run(accountHash(account), hash("pair", code), now + PAIR_TTL_MS);
      return code;
    },
    consumePairCode(code, now = Date.now()) {
      if (typeof code !== "string" || !CODE_FORMAT.test(code)) return null;
      return transaction(() => {
        const match = consumePair.get(hash("pair", code), now);
        if (!match) return null;
        const token = randomBytes(32).toString("base64url");
        saveToken.run(match.account, hash("token", token), now + TOKEN_TTL_MS);
        return token;
      });
    },
    authenticate(token, now = Date.now()) {
      if (typeof token !== "string" || !TOKEN_FORMAT.test(token)) return null;
      return findToken.get(hash("token", token), now)?.account ?? null;
    },
    revoke(token) {
      if (!TOKEN_FORMAT.test(token)) return false;
      return revokeToken.run(hash("token", token)).changes === 1;
    },
    revokeAccount(account) {
      const id = accountHash(account);
      transaction(() => {
        revokeAccountToken.run(id);
        revokeAccountPair.run(id);
      });
    },
    claim(account, now = Date.now()) {
      const lease = randomBytes(16).toString("hex");
      return claimLease.run(account, lease, now + LEASE_MS, now).changes === 1 ? lease : null;
    },
    renew(account, lease, now = Date.now()) {
      return renewLease.run(now + LEASE_MS, account, lease, now).changes === 1;
    },
    release(account, lease) {
      releaseLease.run(account, lease);
    },
    remaining(account, now = Date.now()) {
      return DAILY_MS - (usage.get(account, utcDay(now))?.milliseconds ?? 0);
    },
    charge(account, milliseconds, now = Date.now()) {
      if (!Number.isSafeInteger(milliseconds) || milliseconds <= 0 || milliseconds > DAILY_MS) return false;
      return addUsage.run(account, utcDay(now), milliseconds, DAILY_MS).changes === 1;
    },
    prune(now = Date.now()) {
      prunePairing.run(now);
      pruneCredentials.run(now);
      pruneUsage.run(utcDay(now));
      pruneLeases.run(now);
    },
    close() {
      db.close();
    },
  };
}
