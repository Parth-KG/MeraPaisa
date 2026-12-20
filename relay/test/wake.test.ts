import { env } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { base64url, fromBase64url } from "../src/auth";
import { handle } from "../src/index";
import { MINUTE } from "../src/limits";
import { idOf, pair, Phone, sealed, START } from "./phone";

const TOKEN = "https://oauth2.googleapis.com/token";
const SEND = "https://fcm.googleapis.com/v1/projects/mera-paisa-test/messages:send";

interface Call {
  url: string;
  headers: Headers;
  body: string;
}

/** Google, for these tests. [answers] are for the next messages in turn, and then everything goes well. */
class Google {
  calls: Call[] = [];
  answers: (() => Response)[] = [];
  passes = 0;

  fetch = async (url: string | URL | Request, init?: RequestInit): Promise<Response> => {
    this.calls.push({ url: String(url), headers: new Headers(init?.headers), body: String(init?.body) });
    if (String(url) === TOKEN) return Response.json({ access_token: `pass-${++this.passes}`, expires_in: 3_600 });
    return (this.answers.shift() ?? (() => Response.json({ name: "sent" })))();
  };

  get sent() {
    return this.calls.filter((call) => call.url === SEND).map((call) => JSON.parse(call.body).message);
  }
}

describe("waking a phone", () => {
  let google: Google;
  let keys: CryptoKeyPair;
  let withKey: Env;

  beforeEach(async () => {
    google = new Google();
    vi.stubGlobal("fetch", google.fetch);
    const how = { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256", modulusLength: 2_048, publicExponent: new Uint8Array([1, 0, 1]) };
    keys = (await crypto.subtle.generateKey(how, true, ["sign", "verify"])) as CryptoKeyPair;
    const der = new Uint8Array((await crypto.subtle.exportKey("pkcs8", keys.privateKey)) as ArrayBuffer);
    const lines = btoa(String.fromCharCode(...der)).match(/.{1,64}/g)!.join("\n");
    const file = {
      type: "service_account",
      project_id: "mera-paisa-test",
      private_key: `-----BEGIN PRIVATE KEY-----\n${lines}\n-----END PRIVATE KEY-----\n`,
      client_email: "wakes@mera-paisa-test.iam.gserviceaccount.com",
    };
    withKey = { ...env, FCM_KEY: JSON.stringify(file) };
  });
  afterEach(() => vi.unstubAllGlobals());

  /** One request with the key in place, and everything that is done after its answer. */
  async function send(phone: Phone, method: string, path: string, body?: unknown, using: Env = withKey) {
    const work: Promise<unknown>[] = [];
    const response = await handle(await phone.request(method, path, body), using, phone.now, (it) => work.push(it));
    await Promise.all(work);
    return { status: response.status, body: (await response.json()) as any };
  }

  const post = (phone: Phone, name: string, more: Record<string, unknown> = {}, using?: Env) =>
    send(phone, "POST", `/v1/channels/${idOf("c")}/envelopes`, { envelopes: [{ id: idOf(name), body: sealed(name) }], ...more }, using);

  const wakesBy = (phone: Phone, token: string | null) =>
    phone.send("PUT", "/v1/devices/me/push", { push: token === null ? null : { kind: "fcm", token } });

  it("wakes the other phone, and says nothing but that", async () => {
    const [a, b] = await pair();
    await wakesBy(a, "phone-a");
    await wakesBy(b, "phone-b");
    expect((await post(a, "lunch", { urgent: true })).status).toBe(200);
    expect(google.sent).toEqual([{ fid: "phone-b", data: { w: "1" }, android: { priority: "HIGH" } }]);
    const everything = JSON.stringify(google.calls.map(({ url, body }) => [url, body]));
    for (const secret of [a.id, b.id, idOf("c"), idOf("lunch"), sealed("lunch")]) expect(everything).not.toContain(secret);
  });

  it("only gets a phone out of its sleep for something a person did", async () => {
    const [a, b] = await pair();
    await wakesBy(b, "phone-b");
    await post(a, "one");
    await post(a, "two", { urgent: false });
    await post(a, "three", { urgent: true });
    expect(google.sent.map((message) => message.android.priority)).toEqual(["NORMAL", "NORMAL", "HIGH"]);
    expect((await post(a, "four", { urgent: "yes" })).body).toEqual({ error: "malformed" });
  });

  it("wakes whoever made an invite when it is opened, and whoever opened it when it is accepted", async () => {
    const [a, b] = [await Phone.make(), await Phone.make()];
    await a.register({ kind: "fcm", token: "phone-a" });
    await b.register({ kind: "fcm", token: "phone-b" });
    await send(a, "POST", "/v1/invites", { id: idOf("i"), seconds: 600 });
    expect(google.sent).toEqual([]);
    const join = { channel: idOf("c"), blob: sealed("i") };
    await send(b, "POST", `/v1/invites/${idOf("i")}/join`, join);
    expect(google.sent.map((message) => message.fid)).toEqual(["phone-a"]);
    // Asking again gets the same answer, and bothers nobody.
    await send(b, "POST", `/v1/invites/${idOf("i")}/join`, join);
    await send(a, "POST", `/v1/invites/${idOf("i")}/accept`);
    await send(a, "POST", `/v1/invites/${idOf("i")}/accept`);
    expect(google.sent.map((message) => message.fid)).toEqual(["phone-a", "phone-b"]);
  });

  it("asks nobody when the other phone can't be woken, has left, or there is no key", async () => {
    const [a, b] = await pair();
    await post(a, "one", { urgent: true });
    await wakesBy(b, "phone-b");
    await post(a, "two", { urgent: true }, env);
    await wakesBy(b, null);
    await post(a, "three", { urgent: true });
    await wakesBy(b, "phone-b");
    await b.send("POST", `/v1/channels/${idOf("c")}/leave`);
    expect((await post(a, "four", { urgent: true })).body).toEqual({ error: "closed" });
    expect(google.calls).toEqual([]);
  });

  it("signs the note as Google wants it, and keeps the pass until shortly before it ends", async () => {
    const [a, b] = await pair();
    await wakesBy(b, "phone-b");
    await post(a, "one");
    const note = new URLSearchParams(google.calls[0]!.body);
    expect(google.calls[0]!.url).toBe(TOKEN);
    expect(note.get("grant_type")).toBe("urn:ietf:params:oauth:grant-type:jwt-bearer");
    const [head, claims, signature] = note.get("assertion")!.split(".");
    const read = (part: string) => JSON.parse(new TextDecoder().decode(fromBase64url(part)!));
    expect(read(head!)).toEqual({ alg: "RS256", typ: "JWT" });
    expect(read(claims!)).toEqual({
      iss: "wakes@mera-paisa-test.iam.gserviceaccount.com",
      scope: "https://www.googleapis.com/auth/firebase.messaging",
      aud: TOKEN,
      iat: START / 1_000,
      exp: START / 1_000 + 3_600,
    });
    const text = new TextEncoder().encode(`${head}.${claims}`);
    expect(await crypto.subtle.verify("RSASSA-PKCS1-v1_5", keys.publicKey, fromBase64url(signature!)!, text)).toBe(true);
    expect(base64url(fromBase64url(signature!)!)).toBe(signature);

    a.now = START + 54 * MINUTE;
    await post(a, "two");
    expect(google.passes).toBe(1);
    a.now = START + 56 * MINUTE;
    await post(a, "three");
    expect(google.passes).toBe(2);
    expect(google.calls.filter((call) => call.url === SEND).map((call) => call.headers.get("authorization"))).toEqual([
      "Bearer pass-1", "Bearer pass-1", "Bearer pass-2",
    ]);
  });

  it("forgets a phone that Google says is gone, but not one that goes by a new id by now", async () => {
    const [a, b] = await pair();
    const gone = () => Response.json({ error: { status: "NOT_FOUND", details: [{ errorCode: "UNREGISTERED" }] } }, { status: 404 });
    await wakesBy(b, "old");
    google.answers = [gone];
    await post(a, "one");
    await post(a, "two");
    expect(google.sent.map((message) => message.fid)).toEqual(["old"]);

    await wakesBy(b, "older");
    const renewed = { ...withKey, DB: env.DB };
    google.answers = [gone];
    vi.stubGlobal("fetch", async (url: string, init?: RequestInit) => {
      if (url === SEND) await wakesBy(b, "new");
      return google.fetch(url, init);
    });
    await post(a, "three", {}, renewed);
    vi.stubGlobal("fetch", google.fetch);
    await post(a, "four");
    expect(google.sent.map((message) => message.fid)).toEqual(["old", "older", "new"]);
  });

  it("gets a new pass when Google won't take the one it has", async () => {
    const [a, b] = await pair();
    await wakesBy(b, "phone-b");
    google.answers = [() => Response.json({ error: { status: "UNAUTHENTICATED" } }, { status: 401 })];
    await post(a, "one");
    await post(a, "two");
    expect(google.passes).toBe(2);
    expect((await env.DB.prepare("SELECT push_token FROM devices WHERE id = ?1").bind(b.id).first())!.push_token).toBe("phone-b");
  });

  it("takes the message all the same when Google can't be reached, or the key is no good", async () => {
    const [a, b] = await pair();
    await wakesBy(b, "phone-b");
    for (const [name, answer] of [["down", () => Promise.reject(new Error("no way there"))], ["odd", async () => new Response("<html>")]] as const) {
      vi.stubGlobal("fetch", answer);
      expect((await post(a, name, { urgent: true })).status).toBe(200);
    }
    vi.stubGlobal("fetch", google.fetch);
    for (const [name, key] of [["text", "not a key"], ["other", "{}"], ["half", JSON.stringify({ project_id: "p", client_email: "e", private_key: "nope" })]] as const) {
      expect((await post(a, name, { urgent: true }, { ...env, FCM_KEY: key })).status).toBe(200);
    }
    expect(google.calls).toEqual([]);
    expect((await b.sync({ c: 0 })).body.channels[idOf("c")].envelopes).toHaveLength(5);
  });
});
