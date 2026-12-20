import { base64url } from "./auth";
import { isObject, isText, parseObject } from "./http";
import { GOOGLE_PATIENCE, MINUTE } from "./limits";

/** Work that goes on after the phone has its answer. */
export type Later = (work: Promise<unknown>) => void;

/** The account that sends wake-ups. Sending them is all it may do. */
interface Sender {
  project: string;
  email: string;
  key: string;
}

const GOOGLE = "https://oauth2.googleapis.com/token";
const MAY_SEND = "https://www.googleapis.com/auth/firebase.messaging";

function readSender(env: Env): Sender | null {
  if (!env.FCM_KEY) return null;
  const { project_id: project, client_email: email, private_key: key } = parseObject(new TextEncoder().encode(env.FCM_KEY).buffer as ArrayBuffer);
  return isText(project, 100) && isText(email, 300) && isText(key, 4_096) ? { project, email, key } : null;
}

/** The other phones in a channel. */
export const othersIn = (env: Env, channel: string, sender: string) =>
  env.DB.prepare(
    `SELECT d.id, d.push_token FROM members m JOIN devices d ON d.id = m.device_id
     WHERE m.channel_id = ?1 AND m.device_id <> ?2 AND m.left_at IS NULL AND d.push_token IS NOT NULL`,
  ).bind(channel, sender);

/** The phone at the other end of an invite. */
export const otherOf = (env: Env, invite: string, sender: string) =>
  env.DB.prepare(
    `SELECT d.id, d.push_token FROM invites i JOIN devices d ON d.id IN (i.creator, i.joiner)
     WHERE i.id = ?1 AND d.id <> ?2 AND d.push_token IS NOT NULL`,
  ).bind(invite, sender);

/**
 * Tells phones that something is waiting for them, through Google. It says nothing else: what it is, the
 * phone fetches and opens itself. [urgent] is for something that a person did, and gets a phone out of
 * its sleep. A phone that isn't woken finds out by itself when it next looks, so nothing here is tried again.
 */
export async function wake(env: Env, now: number, phones: D1PreparedStatement, urgent: boolean): Promise<void> {
  try {
    const sender = readSender(env);
    if (!sender) return;
    const [found, kept] = await env.DB.batch([
      phones,
      env.DB.prepare("SELECT value FROM kept WHERE name = 'google' AND expires_at > ?1").bind(now),
    ]);
    const asleep = found!.results as { id: string; push_token: string }[];
    if (asleep.length === 0) return;
    const pass = (kept!.results as { value: string }[])[0]?.value ?? (await askGoogle(env, sender, now));
    await Promise.all(asleep.map((phone) => ring(env, sender, pass, phone, urgent)));
  } catch {
    // Google couldn't be reached. The message itself is safely here, and nobody's ledger waits for this.
  }
}

async function ring(env: Env, sender: Sender, pass: string, phone: { id: string; push_token: string }, urgent: boolean) {
  const answer = await fetch(`https://fcm.googleapis.com/v1/projects/${sender.project}/messages:send`, {
    method: "POST",
    headers: { authorization: `Bearer ${pass}`, "content-type": "application/json" },
    body: JSON.stringify({
      message: { fid: phone.push_token, data: { w: "1" }, android: { priority: urgent ? "HIGH" : "NORMAL" } },
    }),
    signal: AbortSignal.timeout(GOOGLE_PATIENCE),
  });
  const said = await answer.text();
  if (answer.status === 401) {
    await env.DB.prepare("DELETE FROM kept WHERE name = 'google' AND value = ?1").bind(pass).run();
  } else if (answer.status === 404 && said.includes("UNREGISTERED")) {
    // The app is gone from that phone, or goes by a new id, which it may have told us a moment ago.
    await env.DB.prepare("UPDATE devices SET push_kind = NULL, push_token = NULL WHERE id = ?1 AND push_token = ?2")
      .bind(phone.id, phone.push_token)
      .run();
  }
}

/** A pass to send with, for an hour, in exchange for a note signed with the account's key. */
async function askGoogle(env: Env, sender: Sender, now: number): Promise<string> {
  const answer = await fetch(GOOGLE, {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion: await signedNote(sender, Math.floor(now / 1_000)),
    }).toString(),
    signal: AbortSignal.timeout(GOOGLE_PATIENCE),
  });
  const said: unknown = await answer.json();
  if (!answer.ok || !isObject(said) || !isText(said.access_token, 4_096) || !Number.isInteger(said.expires_in)) {
    throw new Error("Google gave no pass");
  }
  await env.DB.prepare("INSERT OR REPLACE INTO kept (name, value, expires_at) VALUES ('google', ?1, ?2)")
    .bind(said.access_token, now + (said.expires_in as number) * 1_000 - 5 * MINUTE)
    .run();
  return said.access_token;
}

async function signedNote(sender: Sender, seconds: number): Promise<string> {
  const encode = (value: unknown) => base64url(new TextEncoder().encode(JSON.stringify(value)));
  const claims = { iss: sender.email, scope: MAY_SEND, aud: GOOGLE, iat: seconds, exp: seconds + 3_600 };
  const text = `${encode({ alg: "RS256", typ: "JWT" })}.${encode(claims)}`;
  const how = { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" };
  const pem = sender.key.replace(/-----[A-Z ]+-----|\s/g, "");
  const key = await crypto.subtle.importKey("pkcs8", Uint8Array.from(atob(pem), (c) => c.charCodeAt(0)), how, false, ["sign"]);
  const signature = await crypto.subtle.sign(how, key, new TextEncoder().encode(text));
  return `${text}.${base64url(new Uint8Array(signature))}`;
}
