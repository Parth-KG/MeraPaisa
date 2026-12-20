import type { Device } from "./auth";
import { DAY, MAX_CHANNELS, MAX_INVITE_SECONDS, MAX_INVITES_A_DAY, MAX_JOIN_BLOB, MIN_INVITE_SECONDS } from "./limits";
import { isRandomId, isText, malformed, parseObject, Refusal } from "./http";
import { type Later, otherOf, wake } from "./wake";

type State = "open" | "joined" | "accepted" | "declined" | "cancelled";

interface Invite {
  creator: string;
  expires_at: number;
  state: State;
  joiner: string | null;
  channel_id: string | null;
  join_blob: string | null;
}

const find = (env: Env, id: string) =>
  env.DB.prepare("SELECT creator, expires_at, state, joiner, channel_id, join_blob FROM invites WHERE id = ?1")
    .bind(id)
    .first<Invite>();

const stateAt = (invite: Invite, now: number) =>
  invite.state === "open" && invite.expires_at <= now ? "expired" : invite.state;

async function refuseIfFull(env: Env, device: Device) {
  const row = await env.DB.prepare("SELECT COUNT(*) AS n FROM members WHERE device_id = ?1 AND left_at IS NULL")
    .bind(device.id)
    .first<{ n: number }>();
  if (row!.n >= MAX_CHANNELS) throw new Refusal(403, "too_many_connections");
}

/** A new QR or link. The secret that goes with it stays in the QR or link, and never comes here. */
export async function create(env: Env, device: Device, now: number, body: ArrayBuffer) {
  const { id, seconds } = parseObject(body);
  if (!isRandomId(id) || !Number.isInteger(seconds)) throw malformed();
  if ((seconds as number) < MIN_INVITE_SECONDS || (seconds as number) > MAX_INVITE_SECONDS) throw malformed();

  const already = await find(env, id);
  if (already?.creator === device.id) return { state: stateAt(already, now), expiresAt: already.expires_at };
  if (already) throw new Refusal(409, "taken");

  await refuseIfFull(env, device);
  const expiresAt = now + (seconds as number) * 1_000;
  const { meta } = await env.DB.prepare(
    `INSERT INTO invites (id, creator, created_at, expires_at, state)
     SELECT ?1, ?2, ?3, ?4, 'open'
     WHERE (SELECT COUNT(*) FROM invites WHERE creator = ?2 AND created_at > ?5) < ?6`,
  )
    .bind(id, device.id, now, expiresAt, now - DAY, MAX_INVITES_A_DAY)
    .run();
  if (meta.changes === 0) throw new Refusal(429, "too_many_invites");
  return { state: "open", expiresAt };
}

/** What has become of it. Only the two phones in it may ask, and only its maker sees the sealed message. */
export async function look(env: Env, device: Device, now: number, id: string) {
  const invite = await find(env, id);
  if (!invite || (invite.creator !== device.id && invite.joiner !== device.id)) throw new Refusal(404, "no_invite");
  const state = stateAt(invite, now);
  if (invite.creator !== device.id || invite.state !== "joined") return { state };
  return { state, joiner: invite.joiner, channel: invite.channel_id, blob: invite.join_blob };
}

/**
 * The first phone to join uses the invite up, whatever happens next. One UPDATE decides it, so two
 * phones at the same moment can't both win. The same phone asking again gets the same answer.
 */
export async function join(env: Env, device: Device, now: number, id: string, body: ArrayBuffer, later: Later) {
  const { channel, blob } = parseObject(body);
  if (!isRandomId(channel) || !isText(blob, MAX_JOIN_BLOB)) throw malformed();
  await refuseIfFull(env, device);
  const { meta } = await env.DB.prepare(
    `UPDATE invites SET state = 'joined', joiner = ?2, joined_at = ?3, channel_id = ?4, join_blob = ?5
     WHERE id = ?1 AND state = 'open' AND expires_at > ?3 AND creator <> ?2`,
  )
    .bind(id, device.id, now, channel, blob)
    .run();
  if (meta.changes > 0) {
    later(wake(env, now, otherOf(env, id, device.id), true));
    return { state: "joined" };
  }

  const invite = await find(env, id);
  if (!invite) throw new Refusal(404, "no_invite");
  if (invite.creator === device.id) throw new Refusal(409, "own_invite");
  if (invite.joiner === device.id) return { state: invite.state };
  if (invite.joiner !== null) throw new Refusal(409, "used");
  throw new Refusal(410, stateAt(invite, now));
}

/**
 * The maker says yes: the channel is made, with both phones in it.
 *
 * The joiner chose the channel's id. Were it one that exists, adding members to it would let two
 * strangers into someone's ledger, so the plain INSERT has to fail and take the whole batch with it.
 */
export async function accept(env: Env, device: Device, now: number, id: string, later: Later) {
  const invite = await mine(env, device, id);
  if (invite.state === "accepted") return { state: "accepted", channel: invite.channel_id };
  if (invite.state !== "joined") throw new Refusal(409, stateAt(invite, now));
  await refuseIfFull(env, device);
  const run = (sql: string, ...values: unknown[]) => env.DB.prepare(sql).bind(...values);
  let failure: unknown = null;
  try {
    await env.DB.batch([
      run("UPDATE invites SET state = 'accepted', join_blob = NULL WHERE id = ?1 AND state = 'joined'", id),
      run(
        `INSERT INTO channels (id, created_at)
         SELECT channel_id, ?2 FROM invites WHERE id = ?1 AND state = 'accepted'`,
        id,
        now,
      ),
      run(
        `INSERT INTO members (channel_id, device_id)
         SELECT channel_id, creator FROM invites WHERE id = ?1 AND state = 'accepted'
         UNION ALL
         SELECT channel_id, joiner FROM invites WHERE id = ?1 AND state = 'accepted'`,
        id,
      ),
    ]);
  } catch (error) {
    failure = error;
  }
  const after = await mine(env, device, id);
  if (after.state === "accepted") {
    later(wake(env, now, otherOf(env, id, device.id), true));
    return { state: "accepted", channel: after.channel_id };
  }
  if (after.state !== "joined") throw new Refusal(409, after.state);
  if (await channelExists(env, invite.channel_id!)) throw new Refusal(409, "taken");
  throw failure ?? new Error("accept changed nothing");
}

/** "Don't connect", once someone has joined. */
export const decline = (env: Env, device: Device, now: number, id: string) =>
  close(env, device, now, id, "joined", "declined");

/** The QR was closed or replaced before anyone joined. If someone just has, the answer says so. */
export const cancel = (env: Env, device: Device, now: number, id: string) =>
  close(env, device, now, id, "open", "cancelled");

async function close(env: Env, device: Device, now: number, id: string, from: State, to: State) {
  await env.DB.prepare("UPDATE invites SET state = ?4, join_blob = NULL WHERE id = ?1 AND creator = ?2 AND state = ?3")
    .bind(id, device.id, from, to)
    .run();
  const invite = await mine(env, device, id);
  if (invite.state !== to) throw new Refusal(409, stateAt(invite, now));
  return { state: to };
}

async function mine(env: Env, device: Device, id: string): Promise<Invite> {
  const invite = await find(env, id);
  if (invite?.creator !== device.id) throw new Refusal(404, "no_invite");
  return invite;
}

const channelExists = async (env: Env, id: string) =>
  (await env.DB.prepare("SELECT 1 FROM channels WHERE id = ?1").bind(id).first()) !== null;
