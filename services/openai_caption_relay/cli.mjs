import { closeSync, openSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import { connectOpenAI, createRelay, listenLoopback } from "./relay.mjs";
import { openState } from "./state.mjs";

function run([command, ...args]) {
  const directory = process.env.LT_RELAY_STATE_DIR ?? join(homedir(), ".livetranscribe-relay");
  if (command === "serve" && args.length === 0) {
    const apiKey = process.env.OPENAI_API_KEY?.trim();
    const port = Number(process.env.LT_RELAY_PORT ?? "8080");
    if (!apiKey || !Number.isInteger(port) || port < 1 || port > 65535) {
      throw new Error("Relay configuration invalid");
    }
    const state = openState(directory);
    const server = createRelay(state, {
      connect: (task, account) => connectOpenAI(apiKey, task, account),
      diagnose: (task, code) => console.error(JSON.stringify({ event: "relay_error", task, code })),
    });
    server.once("error", () => {
      console.error("Relay could not start.");
      state.close();
      process.exitCode = 1;
    });
    server.once("close", () => state.close());
    listenLoopback(server, port, () => console.log("Relay listening on the local interface."));
    for (const signal of ["SIGTERM", "SIGINT"]) {
      process.once(signal, () => server.shutdown());
    }
    return;
  }
  if (command === "issue" && args.length === 2 && /^[A-Za-z0-9_.@-]{1,80}$/.test(args[0])) {
    const state = openState(directory);
    try {
      const output = openSync(args[1], "wx", 0o600);
      try {
        writeFileSync(output, `${state.issuePairCode(args[0])}\n`);
      } finally {
        closeSync(output);
      }
      console.log("Pairing code saved to the selected file. It expires in 10 minutes.");
    } finally {
      state.close();
    }
    return;
  }
  if (command === "revoke" && args.length === 1) {
    const state = openState(directory);
    try {
      state.revokeAccount(args[0]);
      console.log("Account pairing and credential revoked.");
    } finally {
      state.close();
    }
    return;
  }
  throw new Error("Invalid command");
}

try {
  run(process.argv.slice(2));
} catch {
  console.error("Relay command failed. Check state permissions and command arguments.");
  process.exitCode = 1;
}
