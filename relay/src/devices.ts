import { checkSignature, deviceIdOf, fromBase64url, readClaim, type Device } from "./auth";
import { sweepFinishedChannels } from "./cleanup";
import { isObject, isText, malformed, parseObject, Refusal } from "./http";

interface Push {
  kind: string | null;
  token: string | null;
}

/** How to wake a phone: `{"kind": "fcm", "token": ...}` with its Firebase installation id, or null for one that only fetches. */
function readPush(value: unknown): Push {
  if (value === undefined || value === null) return { kind: null, token: null };
  if (!isObject(value) || value.kind !== "fcm" || !isText(value.token, 4_096)) throw malformed();
  return { kind: value.kind, token: value.token };
}

/** A phone says hello, signed with the key its id is made from. Saying it again changes only the push part. */
export async function register(request: Request, env: Env, now: number, body: ArrayBuffer) {
  const claim = readClaim(request, now);
  const { key, push } = parseObject(body);
  const signKey = isText(key, 64) ? fromBase64url(key) : null;
  if (signKey?.length !== 32) throw malformed();
  const { kind, token } = readPush(push);
  if ((await deviceIdOf(signKey)) !== claim.id) throw new Refusal(401, "bad_signature");
  await checkSignature(request, claim, signKey, body);

  const from = request.headers.get("cf-connecting-ip") ?? "local";
  const { success } = await env.REGISTER_LIMIT.limit({ key: from });
  if (!success) throw new Refusal(429, "slow_down", { retryAfter: 60 });

  await env.DB.prepare(
    `INSERT INTO devices (id, sign_key, push_kind, push_token, created_at, last_seen_at)
     VALUES (?1, ?2, ?3, ?4, ?5, ?5)
     ON CONFLICT (id) DO UPDATE SET push_kind = ?3, push_token = ?4, last_seen_at = ?5`,
  )
    .bind(claim.id, key, kind, token, now)
    .run();
  return {};
}

export async function setPush(env: Env, device: Device, body: ArrayBuffer) {
  const { kind, token } = readPush(parseObject(body).push);
  await env.DB.prepare("UPDATE devices SET push_kind = ?2, push_token = ?3 WHERE id = ?1")
    .bind(device.id, kind, token)
    .run();
  return {};
}

/** The phone is done with the relay: it leaves every channel, and nothing about it is kept. */
export async function unregister(env: Env, device: Device, now: number) {
  const run = (sql: string, ...values: unknown[]) => env.DB.prepare(sql).bind(...values);
  await env.DB.batch([
    run("UPDATE members SET left_at = ?2 WHERE device_id = ?1 AND left_at IS NULL", device.id, now),
    run(
      `UPDATE channels SET closed_at = ?2
       WHERE closed_at IS NULL AND id IN (SELECT channel_id FROM members WHERE device_id = ?1)`,
      device.id,
      now,
    ),
    ...sweepFinishedChannels(env),
    run("DELETE FROM invites WHERE creator = ?1 OR joiner = ?1", device.id),
    run("DELETE FROM devices WHERE id = ?1", device.id),
  ]);
  return {};
}
