import { CLOCK_DRIFT, DAY } from "./limits";
import { isDeviceId, isText, Refusal } from "./http";

/** A phone that has proved who it is, and where it stands in the channel it asked about, if any. */
export interface Device {
  id: string;
  sentToday: number;
  channel: { closed: boolean } | null;
}

interface DeviceRow {
  sign_key: string;
  last_seen_at: number;
  sent_day: number;
  sent_today: number;
  member: string | null;
  left_at: number | null;
  closed_at: number | null;
}

const BASE32 = "abcdefghijklmnopqrstuvwxyz234567";

export function base32(bytes: Uint8Array): string {
  let out = "";
  let bits = 0;
  let held = 0;
  for (const byte of bytes) {
    held = (held << 8) | byte;
    bits += 8;
    while (bits >= 5) {
      bits -= 5;
      out += BASE32[(held >> bits) & 31];
    }
    held &= (1 << bits) - 1;
  }
  return bits > 0 ? out + BASE32[(held << (5 - bits)) & 31] : out;
}

export function base64url(bytes: Uint8Array): string {
  return btoa(String.fromCharCode(...bytes)).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
}

/** The bytes of a short Base64url value, or null when it isn't one. Never used on an envelope. */
export function fromBase64url(text: string): Uint8Array<ArrayBuffer> | null {
  if (!/^[A-Za-z0-9_-]*$/.test(text)) return null;
  try {
    return Uint8Array.from(atob(text.replaceAll("-", "+").replaceAll("_", "/")), (c) => c.charCodeAt(0));
  } catch {
    return null;
  }
}

export async function deviceIdOf(signKey: Uint8Array<ArrayBuffer>): Promise<string> {
  return base32(new Uint8Array(await crypto.subtle.digest("SHA-256", signKey)));
}

/** What a phone signs. The method, path and time are in it, so a signature fits one request only. */
export async function signedText(method: string, path: string, time: string, body: ArrayBuffer): Promise<string> {
  const hash = base64url(new Uint8Array(await crypto.subtle.digest("SHA-256", body)));
  return `mp1\n${method}\n${path}\n${time}\n${hash}`;
}

export interface Claim {
  id: string;
  time: string;
  signature: Uint8Array<ArrayBuffer>;
}

/** The three headers, checked for shape and for a clock that is close enough to this one. */
export function readClaim(request: Request, now: number): Claim {
  const id = request.headers.get("mp-device");
  const time = request.headers.get("mp-time");
  const signature = request.headers.get("mp-signature");
  if (!isDeviceId(id) || !isText(time, 15) || !/^\d+$/.test(time) || !isText(signature, 100)) {
    throw new Refusal(401, "unsigned");
  }
  if (Math.abs(Number(time) - now) > CLOCK_DRIFT) throw new Refusal(401, "wrong_time", { now });
  const bytes = fromBase64url(signature);
  if (bytes?.length !== 64) throw new Refusal(401, "bad_signature");
  return { id, time, signature: bytes };
}

export async function checkSignature(request: Request, claim: Claim, signKey: Uint8Array<ArrayBuffer>, body: ArrayBuffer) {
  const text = await signedText(request.method, new URL(request.url).pathname, claim.time, body);
  let valid = false;
  try {
    const key = await crypto.subtle.importKey("raw", signKey, { name: "Ed25519" }, false, ["verify"]);
    valid = await crypto.subtle.verify({ name: "Ed25519" }, key, claim.signature, new TextEncoder().encode(text));
  } catch {
    valid = false; // Not a point on the curve.
  }
  if (!valid) throw new Refusal(401, "bad_signature");
}

/**
 * Who is asking. [channelId] brings back whether they are in that channel in the same read.
 *
 * Being seen is written down at most once a day, because every row written counts against the
 * free plan's allowance.
 */
export async function authenticate(
  request: Request,
  env: Env,
  now: number,
  body: ArrayBuffer,
  channelId: string | null = null,
): Promise<Device> {
  const claim = readClaim(request, now);
  const row = await env.DB.prepare(
    `SELECT d.sign_key, d.last_seen_at, d.sent_day, d.sent_today, m.channel_id AS member, m.left_at, c.closed_at
     FROM devices d
     LEFT JOIN members m ON m.channel_id = ?2 AND m.device_id = d.id
     LEFT JOIN channels c ON c.id = m.channel_id
     WHERE d.id = ?1`,
  )
    .bind(claim.id, channelId)
    .first<DeviceRow>();
  if (!row) throw new Refusal(401, "unknown_device");
  await checkSignature(request, claim, fromBase64url(row.sign_key)!, body);

  const { success } = await env.DEVICE_LIMIT.limit({ key: claim.id });
  if (!success) throw new Refusal(429, "slow_down", { retryAfter: 60 });

  if (now - row.last_seen_at > DAY) {
    await env.DB.prepare("UPDATE devices SET last_seen_at = ?2 WHERE id = ?1").bind(claim.id, now).run();
  }
  return {
    id: claim.id,
    sentToday: row.sent_day === Math.floor(now / DAY) ? row.sent_today : 0,
    channel: row.member !== null && row.left_at === null ? { closed: row.closed_at !== null } : null,
  };
}
