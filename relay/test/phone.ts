import { env } from "cloudflare:workers";
import { base64url, deviceIdOf, signedText } from "../src/auth";
import { handle } from "../src/index";

export interface Answer {
  status: number;
  // Whatever the relay said. Each test checks what it expects of it.
  body: any;
}

export const START = 1_800_000_000_000;

/** For tests without a key to send wake-ups with, where nothing is left to do after the answer. */
export const noWait = () => {};

let registrations = 0;

/** A name as an id: short names stand for 22-character ids. */
export const idOf = (name: string) => name.padEnd(22, "_");
export const nameOf = (id: string) => id.replace(/_+$/, "");

/** A phone with a key of its own, that signs what it sends the way the app does. */
export class Phone {
  now = START;

  private constructor(
    readonly id: string,
    readonly publicKey: string,
    private readonly privateKey: CryptoKey,
  ) {}

  static async make(): Promise<Phone> {
    const pair = (await crypto.subtle.generateKey({ name: "Ed25519" }, true, ["sign", "verify"])) as CryptoKeyPair;
    const raw = new Uint8Array((await crypto.subtle.exportKey("raw", pair.publicKey)) as ArrayBuffer);
    return new Phone(await deviceIdOf(raw), base64url(raw), pair.privateKey);
  }

  async request(method: string, path: string, body?: unknown, change: (headers: Headers) => void = () => {}) {
    const text = body === undefined ? "" : typeof body === "string" ? body : JSON.stringify(body);
    const bytes = new TextEncoder().encode(text);
    const time = String(this.now);
    const signed = await signedText(method, path, time, bytes.buffer as ArrayBuffer);
    const signature = await crypto.subtle.sign({ name: "Ed25519" }, this.privateKey, new TextEncoder().encode(signed));
    const headers = new Headers({
      "mp-device": this.id,
      "mp-time": time,
      "mp-signature": base64url(new Uint8Array(signature)),
    });
    change(headers);
    return new Request(`https://relay.test${path}`, { method, headers, body: text === "" ? null : bytes });
  }

  async send(method: string, path: string, body?: unknown, change?: (headers: Headers) => void): Promise<Answer> {
    const response = await handle(await this.request(method, path, body, change), env, this.now, noWait);
    return { status: response.status, body: await response.json() };
  }

  /** Each registration comes from an address of its own, or the limit on them would stop the tests. */
  register(push: unknown = null, address = `10.0.${registrations >> 8}.${registrations++ & 255}`) {
    return this.send("POST", "/v1/devices", { key: this.publicKey, push }, (h) => h.set("cf-connecting-ip", address));
  }

  post(channel: string, names: string[], body: (name: string) => string = sealed) {
    const envelopes = names.map((name) => ({ id: idOf(name), body: body(name) }));
    return this.send("POST", `/v1/channels/${idOf(channel)}/envelopes`, { envelopes });
  }

  sync(from: Record<string, number>) {
    const cursors = Object.fromEntries(Object.entries(from).map(([name, seq]) => [idOf(name), seq]));
    return this.send("POST", "/v1/sync", { cursors });
  }
}

export const sealed = (name: string) => `sealed-${name}`;

/** Two phones with a channel between them. */
export async function connect(a: Phone, b: Phone, channel: string, invite = `to-${channel}`): Promise<Answer> {
  await a.register();
  await b.register();
  await a.send("POST", "/v1/invites", { id: idOf(invite), seconds: 600 });
  await b.send("POST", `/v1/invites/${idOf(invite)}/join`, { channel: idOf(channel), blob: sealed(invite) });
  return a.send("POST", `/v1/invites/${idOf(invite)}/accept`);
}

export async function pair(channel = "c"): Promise<[Phone, Phone]> {
  const phones: [Phone, Phone] = [await Phone.make(), await Phone.make()];
  await connect(...phones, channel);
  return phones;
}

export async function rows(table: string): Promise<number> {
  return (await env.DB.prepare(`SELECT COUNT(*) AS n FROM ${table}`).first<{ n: number }>())!.n;
}
