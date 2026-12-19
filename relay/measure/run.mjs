// Measures the relay's CPU time against the free plan's 10 ms.
//
//   npm run measure                           puts measure/worker.ts on relay-dev, drives it, reads
//                                             the CPU time of every request, then puts the relay back
//   npm run measure -- --only-drive <url>     only drives a relay that is already running, such as
//                                             one on this computer, to check this script
//   ... --rounds <n>                          fewer or more ordinary requests; 34 is about 2,000
//
// It passes when 99 in 100 ordinary requests take 5 ms or less, the largest allowed ones 8 ms or
// less, and none is stopped for going over.
import { execFileSync, spawn } from "node:child_process";
import { createHash, generateKeyPairSync, randomBytes, sign } from "node:crypto";
import { setTimeout as wait } from "node:timers/promises";

const RELAY = "https://relay-dev.merapaisa.workers.dev";
const PAIRS = 5; // Ten phones: one address may register ten a minute.

const rounds = process.argv.indexOf("--rounds");
const ROUNDS = rounds > 0 ? Number(process.argv[rounds + 1]) : 34;
const LARGE_ROUNDS = 12;
const local = process.argv.indexOf("--only-drive");
const url = local > 0 ? process.argv[local + 1] : RELAY;

const id = () => randomBytes(16).toString("base64url");
const text = (size) => randomBytes(Math.ceil((size * 3) / 4)).toString("base64url").slice(0, size);

function base32(bytes) {
  const bits = [...bytes].map((b) => b.toString(2).padStart(8, "0")).join("");
  return bits.match(/.{1,5}/g).map((b) => "abcdefghijklmnopqrstuvwxyz234567"[parseInt(b.padEnd(5, "0"), 2)]).join("");
}

const answers = {};

class Phone {
  constructor() {
    const { publicKey, privateKey } = generateKeyPairSync("ed25519");
    this.key = publicKey.export({ format: "der", type: "spki" }).subarray(-32);
    this.privateKey = privateKey;
    this.id = base32(createHash("sha256").update(this.key).digest());
  }

  async send(kind, method, path, body) {
    const bytes = body === undefined ? "" : JSON.stringify(body);
    const time = String(Date.now());
    const signed = ["mp1", method, path, time, createHash("sha256").update(bytes).digest("base64url")].join("\n");
    const response = await fetch(url + path, {
      method,
      body: bytes || undefined,
      headers: {
        "user-agent": "MeraPaisa/measure",
        "x-measure": kind,
        "mp-device": this.id,
        "mp-time": time,
        "mp-signature": sign(null, Buffer.from(signed), this.privateKey).toString("base64url"),
      },
    });
    const answer = await response.text();
    const label = `${kind} ${response.status}`;
    answers[label] = (answers[label] ?? 0) + 1;
    if (!response.ok) throw new Error(`${kind}: ${response.status} ${answer.slice(0, 200)}`);
    return JSON.parse(answer);
  }
}

async function connect(a, b) {
  const [invite, channel] = [id(), id()];
  for (const phone of [a, b]) await phone.send("setup", "POST", "/v1/devices", { key: phone.key.toString("base64url"), push: null });
  await a.send("setup", "POST", "/v1/invites", { id: invite, seconds: 600 });
  await b.send("setup", "POST", `/v1/invites/${invite}/join`, { channel, blob: text(600) });
  await a.send("setup", "POST", `/v1/invites/${invite}/accept`);
  return channel;
}

/** What two connected phones do all day: one posts, both fetch, and each tells the relay it has it. */
async function ordinary(a, b, channel, reached) {
  for (let round = 0; round < ROUNDS; round++) {
    const started = Date.now();
    for (const [from, to] of [[a, b], [b, a]]) {
      const kind = round % 3 === 2 ? "sign" : "small";
      const { envelopes } = await from.send(kind, "POST", `/v1/channels/${channel}/envelopes`, {
        envelopes: [{ id: id(), body: text(2_800) }],
      });
      await to.send("small", "POST", "/v1/sync", { cursors: { [channel]: reached.seq } });
      reached.seq = envelopes[0].seq;
      await to.send("small", "POST", "/v1/sync", { cursors: { [channel]: reached.seq } });
      await from.send("small", "POST", "/v1/sync", { cursors: { [channel]: reached.seq } });
      for (let i = 0; i < 2; i++) await to.send("small", "POST", "/v1/sync", { cursors: { [channel]: reached.seq } });
    }
    await wait(Math.max(0, 4_000 - (Date.now() - started))); // Under 120 a minute for each phone.
  }
}

/** The largest post and the largest answer there can be: 128 KB up, twice, then 256 KB down. */
async function large(a, b, channel, reached) {
  let last = 0;
  for (let i = 0; i < 2; i++) {
    const body = Array.from({ length: 32 }, () => ({ id: id(), body: text(4_096) }));
    const { envelopes } = await a.send("large-post", "POST", `/v1/channels/${channel}/envelopes`, { envelopes: body });
    last = envelopes.at(-1).seq;
  }
  while (reached.seq < last) {
    const answer = await b.send("large-sync", "POST", "/v1/sync", { cursors: { [channel]: reached.seq } });
    reached.seq = answer.channels[channel].envelopes.at(-1).seq;
  }
}

async function drive() {
  const pairs = [];
  for (let i = 0; i < PAIRS; i++) {
    const [a, b] = [new Phone(), new Phone()];
    pairs.push({ a, b, channel: await connect(a, b), reached: { seq: 0 } });
  }
  try {
    for (let round = 0; round < LARGE_ROUNDS; round++) {
      for (const p of pairs) await large(p.a, p.b, p.channel, p.reached);
    }
    await Promise.all(pairs.map((p) => ordinary(p.a, p.b, p.channel, p.reached)));
  } finally {
    for (const { a, b } of pairs) for (const phone of [a, b]) await phone.send("setup", "DELETE", "/v1/devices/me").catch(() => {});
  }
}

const wrangler = (...args) =>
  execFileSync("npx", ["wrangler", ...args], { stdio: ["ignore", "inherit", "inherit"], env: { ...process.env, WRANGLER_SEND_METRICS: "false" } });

/** Cuts a stream of JSON objects written one after another into the objects. */
function* objects(buffer) {
  let depth = 0, start = -1, quoted = false;
  for (let i = 0; i < buffer.text.length; i++) {
    const c = buffer.text[i];
    if (quoted) { if (c === "\\") i++; else if (c === '"') quoted = false; continue; }
    if (c === '"') quoted = true;
    else if (c === "{") { if (depth++ === 0) start = i; }
    else if (c === "}" && --depth === 0) { yield JSON.parse(buffer.text.slice(start, i + 1)); buffer.done = i + 1; }
  }
}

function report(events) {
  const kinds = {};
  for (const event of events) {
    const kind = event.event?.request?.headers?.["x-measure"] ?? "other";
    (kinds[kind] ??= { times: [], stopped: 0 }).times.push(event.cpuTime);
    if (event.outcome !== "ok") kinds[kind].stopped++;
  }
  const at = (times, share) => times[Math.min(times.length - 1, Math.ceil(times.length * share) - 1)];
  console.log("\nkind         requests   median   99 in 100   most   not ok");
  for (const [kind, { times, stopped }] of Object.entries(kinds)) {
    times.sort((x, y) => x - y);
    const cells = [times.length, at(times, 0.5), at(times, 0.99), times.at(-1), stopped];
    console.log(kind.padEnd(12), ...cells.map((v, i) => String(v).padStart([8, 8, 11, 6, 8][i])));
  }
}

if (local > 0) {
  const started = Date.now();
  await drive();
  console.log(answers, `${Math.round((Date.now() - started) / 1_000)} s`);
} else {
  const { privateKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
  const key = privateKey.export({ format: "der", type: "pkcs8" }).toString("base64");
  wrangler("deploy", "measure/worker.ts", "--env", "dev", "--var", `MEASURE_KEY:${key}`);
  const tail = spawn("npx", ["wrangler", "tail", "--env", "dev", "--format", "json"], { stdio: ["ignore", "pipe", "inherit"] });
  const heard = { text: "", done: 0 };
  tail.stdout.on("data", (chunk) => (heard.text += chunk));
  try {
    // The tail is listening once it hears a request of ours.
    for (let i = 0; i < 60 && !heard.text.includes("x-measure"); i++) {
      await fetch(url, { headers: { "x-measure": "warm-up", "user-agent": "MeraPaisa/measure" } });
      await wait(1_000);
    }
    await drive();
    for (let before = -1; before !== heard.text.length; ) { before = heard.text.length; await wait(5_000); }
  } finally {
    tail.kill("SIGINT");
    wrangler("deploy", "--env", "dev");
  }
  console.log(answers);
  report([...objects(heard)]);
}
