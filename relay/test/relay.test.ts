import { env, exports } from "cloudflare:workers";
import { describe, expect, it } from "vitest";
import signatures from "../cases/signatures.json";
import { base32, deviceIdOf, fromBase64url, signedText } from "../src/auth";
import { handle } from "../src/index";
import { MAX_BODY, MAX_STORED, MAX_SYNC_ENVELOPES, MINUTE } from "../src/limits";
import { connect, idOf, pair, Phone, rows, sealed, START } from "./phone";

describe("who is asking", () => {
  it.each(signatures)("agrees with the app about $method $path", async (v) => {
    const key = fromBase64url(v.publicKey)!;
    expect(await deviceIdOf(key)).toBe(v.deviceId);
    const body = new TextEncoder().encode(v.body);
    expect(await signedText(v.method, v.path, v.time, body.buffer as ArrayBuffer)).toBe(v.signedText);

    const headers = { "mp-device": v.deviceId, "mp-time": v.time, "mp-signature": v.signature };
    const send = (signature = v.signature) =>
      handle(
        new Request(`https://relay.test${v.path}`, {
          method: v.method,
          headers: { ...headers, "mp-signature": signature },
          body: v.body === "" ? null : v.body,
        }),
        env,
        Number(v.time),
      );
    if (v.path !== "/v1/devices") {
      await env.DB.prepare("INSERT INTO devices (id, sign_key, created_at, last_seen_at) VALUES (?1, ?2, ?3, ?3)")
        .bind(v.deviceId, v.publicKey, Number(v.time))
        .run();
    }
    const flipped = (v.signature[0] === "A" ? "B" : "A") + v.signature.slice(1);
    expect((await send(flipped)).status).toBe(401);
    expect((await send()).status).toBe(200);
  });

  it("writes Base32 as RFC 4648 does", () => {
    const of = (text: string) => base32(new TextEncoder().encode(text));
    expect(["", "f", "fo", "foo", "foob", "fooba", "foobar"].map(of)).toEqual([
      "", "my", "mzxq", "mzxw6", "mzxw6yq", "mzxw6ytb", "mzxw6ytboi",
    ]);
  });

  it("refuses a request that was changed, borrowed or aimed elsewhere", async () => {
    const [a, b] = await pair();
    const bad = { status: 401, body: { error: "bad_signature" } };
    expect(await a.send("POST", "/v1/sync", { cursors: {} }, (h) => h.set("mp-device", b.id))).toEqual(bad);
    expect(await a.send("POST", "/v1/sync", { cursors: {} }, (h) => h.set("mp-time", String(a.now + 1)))).toEqual(bad);

    const signed = await a.request("POST", `/v1/channels/${idOf("c")}/leave`);
    const elsewhere = new Request("https://relay.test/v1/sync", { method: "POST", headers: signed.headers });
    expect((await handle(elsewhere, env, a.now)).status).toBe(401);
    const changed = new Request(signed.url, { method: "POST", headers: signed.headers, body: "{}" });
    expect((await handle(changed, env, a.now)).status).toBe(401);
    expect((await handle(signed, env, a.now)).status).toBe(200);
  });

  it("refuses a request with no signature, or a phone it doesn't know", async () => {
    const phone = await Phone.make();
    expect(await phone.send("POST", "/v1/sync", { cursors: {} })).toEqual({ status: 401, body: { error: "unknown_device" } });
    for (const header of ["mp-device", "mp-time", "mp-signature"]) {
      const answer = await phone.send("POST", "/v1/sync", { cursors: {} }, (h) => h.delete(header));
      expect(answer).toEqual({ status: 401, body: { error: "unsigned" } });
    }
  });

  it("tells a phone whose clock is wrong what the time is", async () => {
    const [a] = await pair();
    const ask = async (drift: number) => {
      const request = await a.request("POST", "/v1/sync", { cursors: {} });
      const response = await handle(request, env, a.now + drift);
      return { status: response.status, body: await response.json() };
    };
    expect((await ask(5 * MINUTE)).status).toBe(200);
    expect((await ask(-5 * MINUTE)).status).toBe(200);
    const late = START + 5 * MINUTE + 1;
    expect(await ask(5 * MINUTE + 1)).toEqual({ status: 401, body: { error: "wrong_time", now: late } });
    const early = START - 5 * MINUTE - 1;
    expect(await ask(-5 * MINUTE - 1)).toEqual({ status: 401, body: { error: "wrong_time", now: early } });
  });

  it("won't register a key under another phone's id", async () => {
    const [a, b] = [await Phone.make(), await Phone.make()];
    const refused = { status: 401, body: { error: "bad_signature" } };
    expect(await a.send("POST", "/v1/devices", { key: b.publicKey, push: null })).toEqual(refused);
    const asB = (headers: Headers) => headers.set("mp-device", b.id);
    expect(await a.send("POST", "/v1/devices", { key: a.publicKey, push: null }, asB)).toEqual(refused);
    expect(await a.send("POST", "/v1/devices", { key: b.publicKey, push: null }, asB)).toEqual(refused);
    expect(await rows("devices")).toBe(0);
  });

  it("never hands out how to wake a phone", async () => {
    const [a, b] = [await Phone.make(), await Phone.make()];
    await connect(a, b, "c");
    await b.send("PUT", "/v1/devices/me/push", { push: { kind: "fcm", token: "wake-b" } });
    const kept = await env.DB.prepare("SELECT push_token FROM devices WHERE id = ?1").bind(b.id).first();
    expect(kept).toEqual({ push_token: "wake-b" });
    await b.post("c", ["m1"]);
    const seen = [await a.sync({ c: 0 }), await a.send("GET", `/v1/invites/${idOf("to-c")}`), await a.register()];
    expect(JSON.stringify(seen)).not.toContain("wake-b");
    await b.register(null);
    expect(await env.DB.prepare("SELECT push_token FROM devices WHERE id = ?1").bind(b.id).first()).toEqual({ push_token: null });
  });
});

describe("messages", () => {
  it("numbers messages without a gap when both phones post at once", async () => {
    const [a, b] = await pair();
    const posts = Array.from({ length: 20 }, (_, i) => (i % 2 ? a : b).post("c", [`m${i}x`, `m${i}y`]));
    const answers = await Promise.all(posts);
    expect(answers.every((x) => x.status === 200)).toBe(true);
    const numbers = answers.flatMap((x) => x.body.envelopes.map((e: { seq: number }) => e.seq));
    expect(numbers.sort((x, y) => x - y)).toEqual(Array.from({ length: 40 }, (_, i) => i + 1));
    for (const x of answers) expect(x.body.envelopes[1].seq).toBe(x.body.envelopes[0].seq + 1);
  });

  it("gives the same message one number when it is sent many times at once", async () => {
    const [a] = await pair();
    const answers = await Promise.all(Array.from({ length: 8 }, () => a.post("c", ["m1", "m2"])));
    for (const x of answers) expect(x.body.envelopes.map((e: { seq: number }) => e.seq)).toEqual([1, 2]);
    expect(await rows("envelopes")).toBe(2);
  });

  it("lets one phone in when two join at once", async () => {
    const [a, ...others] = await Promise.all(Array.from({ length: 7 }, () => Phone.make()));
    for (const phone of [a!, ...others]) await phone.register();
    await a!.send("POST", "/v1/invites", { id: idOf("inv"), seconds: 600 });
    const answers = await Promise.all(
      others.map((x, i) => x.send("POST", `/v1/invites/${idOf("inv")}/join`, { channel: idOf(`c${i}`), blob: "sealed" })),
    );
    expect(answers.map((x) => x.status).sort()).toEqual([200, 409, 409, 409, 409, 409]);
  });

  it("makes one channel when accepted many times at once", async () => {
    const [a, b] = [await Phone.make(), await Phone.make()];
    await a.register();
    await b.register();
    await a.send("POST", "/v1/invites", { id: idOf("inv"), seconds: 600 });
    await b.send("POST", `/v1/invites/${idOf("inv")}/join`, { channel: idOf("c"), blob: "sealed" });
    const answers = await Promise.all(Array.from({ length: 5 }, () => a.send("POST", `/v1/invites/${idOf("inv")}/accept`)));
    expect(answers).toEqual(answers.map(() => ({ status: 200, body: { state: "accepted", channel: idOf("c") } })));
    expect([await rows("channels"), await rows("members")]).toEqual([1, 2]);
  });

  it("hands over a long absence in parts, each message once and in order", async () => {
    const [a, b] = await pair();
    const body = "x".repeat(MAX_BODY);
    for (let i = 0; i < 2; i++) await a.post("c", Array.from({ length: 10 }, (_, n) => `big${i}-${n}`), () => body);
    for (let i = 0; i < 9; i++) await a.post("c", Array.from({ length: 32 }, (_, n) => `small${i}-${n}`));
    const got: number[] = [];
    let parts = 0;
    for (let more = true; more; parts++) {
      const answer = await b.sync({ c: got.length });
      const { envelopes } = answer.body.channels[idOf("c")];
      expect(envelopes.length).toBeGreaterThan(0);
      expect(envelopes.length).toBeLessThanOrEqual(MAX_SYNC_ENVELOPES);
      expect(JSON.stringify(envelopes).length).toBeLessThan(600_000);
      got.push(...envelopes.map((e: { seq: number }) => e.seq));
      more = answer.body.more;
    }
    expect(got).toEqual(Array.from({ length: 20 + 9 * 32 }, (_, i) => i + 1));
    expect(parts).toBe(5); // Five large ones fill a part; the fourth also takes small ones, up to 256 in all.
    expect((await a.sync({ c: 0 })).body.more).toBe(true); // Its own come without bodies, but 256 at a time.
  });

  it("keeps a body exactly as it came", async () => {
    const [a, b] = await pair();
    const odd = 'Az09-_+/= "quoted" \\ \u0000 ₹ 😀';
    await a.post("c", ["m1"], () => odd);
    expect((await b.sync({ c: 0 })).body.channels[idOf("c")].envelopes[0].body).toBe(odd);
  });
});

describe("limits", () => {
  it("refuses what is too large, and takes what just fits", async () => {
    const [a] = await pair();
    const large = { status: 413, body: { error: "too_large" } };
    expect((await a.post("c", ["m1"], () => "x".repeat(MAX_BODY))).status).toBe(200);
    expect(await a.post("c", ["m2"], () => "x".repeat(MAX_BODY + 1))).toEqual(large);
    expect(await a.post("c", Array.from({ length: 33 }, (_, i) => `n${i}`))).toEqual(large);
    expect(await a.post("c", Array.from({ length: 12 }, (_, i) => `n${i}`), () => "x".repeat(MAX_BODY))).toEqual(large);
    expect(await a.send("POST", "/v1/sync", { cursors: {}, more: "x".repeat(40_000) })).toEqual(large);
    expect(await rows("envelopes")).toBe(1);
  });

  it("refuses what isn't a message", async () => {
    const [a] = await pair();
    const to = `/v1/channels/${idOf("c")}/envelopes`;
    const one = { id: idOf("m1"), body: "x" };
    const wrong = [
      "not json", "[]", { envelopes: [] }, { envelopes: [one, one] }, { envelopes: [{ ...one, id: "short" }] },
      { envelopes: [{ ...one, body: 5 }] }, { envelopes: [null] }, { envelopes: {} }, {},
    ];
    for (const body of wrong) {
      expect(await a.send("POST", to, body), JSON.stringify(body)).toEqual({ status: 400, body: { error: "malformed" } });
    }
    for (const cursors of [{ short: 1 }, { [idOf("c")]: -1 }, { [idOf("c")]: 1.5 }, { [idOf("c")]: "1" }, [1]]) {
      expect((await a.send("POST", "/v1/sync", { cursors })).status, JSON.stringify(cursors)).toBe(400);
    }
    expect(await rows("envelopes")).toBe(0);
  });

  it("stops a phone at 120 requests a minute, and an address at 10 registrations", async () => {
    const [a, b] = await pair();
    const statuses: number[] = [];
    for (let i = 0; i < 125; i++) statuses.push((await a.sync({})).status);
    expect(statuses.filter((s) => s === 429).length).toBeGreaterThan(0);
    expect((await b.sync({})).status).toBe(200);

    const registered: number[] = [];
    for (let i = 0; i < 12; i++) registered.push((await (await Phone.make()).register(null, "10.9.9.9")).status);
    expect(registered.slice(0, 10)).toEqual(Array(10).fill(200));
    expect(registered.slice(10)).toEqual([429, 429]);
  });

  it("stops at 2,000 messages and 20 invites a day, and starts again the next day", async () => {
    const [a] = await pair();
    await env.DB.prepare("UPDATE devices SET sent_day = ?1, sent_today = 1999").bind(Math.floor(START / 86_400_000)).run();
    expect(await a.post("c", ["m1", "m2"])).toEqual({ status: 429, body: { error: "too_many_today" } });
    expect((await a.post("c", ["m1"])).status).toBe(200);
    expect((await a.post("c", ["m2"])).status).toBe(429);

    const invite = (name: string) => a.send("POST", "/v1/invites", { id: idOf(name), seconds: 600 });
    for (let i = 1; i < 20; i++) expect((await invite(`inv${i}`)).status).toBe(200); // `pair` made one.
    expect(await invite("inv20")).toEqual({ status: 429, body: { error: "too_many_invites" } });

    a.now += 25 * 60 * MINUTE;
    expect((await a.post("c", ["m2"])).status).toBe(200);
    expect((await invite("inv20")).status).toBe(200);
  });

  it("says when a channel is full, and has room again once the messages are fetched", async () => {
    const [a, b] = await pair();
    await env.DB.prepare("UPDATE channels SET stored = ?1").bind(MAX_STORED - 5).run();
    expect(await a.post("c", ["m1"])).toEqual({ status: 507, body: { error: "full" } });
    expect((await a.post("c", ["m1"], () => "small")).status).toBe(200);
    for (const phone of [a, b]) await phone.sync({ c: 1 });
    await (await import("../src/cleanup")).cleanup(env, START);
    expect(await env.DB.prepare("SELECT stored FROM channels").first()).toEqual({ stored: 0 });
    expect((await a.post("c", ["m2"])).body.envelopes[0].seq).toBe(2);
  });

  it("keeps count of what is stored", async () => {
    const [a, b] = await pair();
    await a.post("c", ["m1", "m2"]);
    await a.post("c", ["m2", "m3"]);
    await b.post("c", ["m4"]);
    const size = ["m1", "m2", "m3", "m4"].reduce((sum, name) => sum + sealed(name).length, 0);
    expect(await env.DB.prepare("SELECT stored, next_seq FROM channels").first()).toEqual({ stored: size, next_seq: 5 });
  });

  it("holds an invite to between a minute and a day", async () => {
    const [a] = await pair();
    for (const seconds of [59, 86_401, 1.5, "600", undefined]) {
      expect((await a.send("POST", "/v1/invites", { id: idOf("inv"), seconds })).status, String(seconds)).toBe(400);
    }
    expect((await a.send("POST", "/v1/invites", { id: idOf("inv"), seconds: 86_400 })).status).toBe(200);
  });
});

describe("the rest", () => {
  it("has no route that changes, deletes or lists messages", async () => {
    const [a] = await pair();
    const path = `/v1/channels/${idOf("c")}/envelopes`;
    for (const method of ["GET", "PUT", "PATCH", "DELETE"]) expect((await a.send(method, path, method === "GET" ? undefined : {})).status).toBe(404);
    for (const path of ["/v1", "/v2/sync", "/v1/channels/short/leave", "/v1/devices", "/v1/sync/x/y/z"]) {
      expect((await a.send("GET", path)).status, path).toBe(404);
    }
  });

  it("says what it is to a browser, and answers a phone in JSON", async () => {
    const about = await exports.default.fetch("https://relay.test/");
    expect(await about.text()).toContain("Mera Paisa's relay is working.");
    const nothing = await exports.default.fetch("https://relay.test/v1/nothing");
    expect([nothing.status, await nothing.json()]).toEqual([404, { error: "no_such_route" }]);
  });

  it("says to try later when the database can't answer, and nothing more", async () => {
    const a = await Phone.make();
    const broken = { ...env, DB: { prepare: () => { throw new Error("D1_ERROR: private detail"); } } } as unknown as Env;
    const response = await handle(await a.request("POST", "/v1/sync", { cursors: {} }), broken, a.now);
    expect([response.status, await response.json()]).toEqual([503, { error: "try_later" }]);
  });
});
