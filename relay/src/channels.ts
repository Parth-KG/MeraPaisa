import type { Device } from "./auth";
import { sweepFinishedChannels } from "./cleanup";
import {
  DAY,
  MAX_BODY,
  MAX_CHANNELS,
  MAX_POST_ENVELOPES,
  MAX_POST_SIZE,
  MAX_SENT_A_DAY,
  MAX_STORED,
  MAX_SYNC_ENVELOPES,
  MAX_SYNC_SIZE,
} from "./limits";
import { isObject, isRandomId, isText, malformed, parseObject, Refusal } from "./http";
import { type Later, othersIn, wake } from "./wake";

interface Envelope {
  id: string;
  body: string;
}

interface Post {
  envelopes: Envelope[];
  /** A person did something, and the other one should hear of it now. */
  urgent: boolean;
}

function readPost(body: ArrayBuffer): Post {
  const { envelopes, urgent = false } = parseObject(body);
  if (!Array.isArray(envelopes) || envelopes.length === 0 || typeof urgent !== "boolean") throw malformed();
  if (envelopes.length > MAX_POST_ENVELOPES) throw new Refusal(413, "too_large");
  const seen = new Set<string>();
  let size = 0;
  for (const item of envelopes as unknown[]) {
    if (!isObject(item) || !isRandomId(item.id) || typeof item.body !== "string" || seen.has(item.id)) throw malformed();
    if (!isText(item.body, MAX_BODY)) throw new Refusal(413, "too_large");
    seen.add(item.id);
    size += item.body.length;
  }
  if (size > MAX_POST_SIZE) throw new Refusal(413, "too_large");
  return { envelopes: envelopes as Envelope[], urgent };
}

/**
 * Numbers sealed messages and keeps them for the other phone, which is woken to fetch them.
 *
 * Everything happens in one transaction: the messages take the channel's next numbers, in the order
 * they were sent, with no gaps. One already here keeps the number it has, so a phone that lost the
 * answer can simply send again.
 *
 * The bodies go to the database as one JSON value and are taken apart there. The database client
 * turns bytes into a list of numbers, which takes about forty times as long as passing text.
 */
export async function post(env: Env, device: Device, now: number, channel: string, body: ArrayBuffer, later: Later) {
  if (!device.channel) throw new Refusal(403, "not_connected");
  if (device.channel.closed) throw new Refusal(410, "closed");
  const { envelopes, urgent } = readPost(body);
  if (device.sentToday + envelopes.length > MAX_SENT_A_DAY) throw new Refusal(429, "too_many_today");

  const ids = JSON.stringify(envelopes.map((e) => e.id));
  const size = envelopes.reduce((sum, e) => sum + e.body.length, 0);
  const results = await env.DB.batch<{ id: string; seq: number }>([
    env.DB.prepare(
      `INSERT INTO envelopes (channel_id, seq, id, sender, size, created_at, body)
       SELECT c.id, c.next_seq - 1 + ROW_NUMBER() OVER (ORDER BY j.key), j.value ->> 'id', ?3,
              LENGTH(j.value ->> 'body'), ?4, j.value ->> 'body'
       FROM json_each(?2) j
       JOIN channels c ON c.id = ?1 AND c.closed_at IS NULL AND c.stored + ?5 <= ?6
       JOIN members m ON m.channel_id = c.id AND m.device_id = ?3 AND m.left_at IS NULL
       WHERE NOT EXISTS (SELECT 1 FROM envelopes e WHERE e.channel_id = c.id AND e.id = j.value ->> 'id')`,
    ).bind(channel, JSON.stringify(envelopes.map(({ id, body }) => ({ id, body }))), device.id, now, size, MAX_STORED),
    env.DB.prepare(
      `UPDATE channels SET
         stored = stored + (SELECT COALESCE(SUM(size), 0) FROM envelopes WHERE channel_id = ?1 AND seq >= next_seq),
         next_seq = (SELECT MAX(seq) + 1 FROM envelopes WHERE channel_id = ?1 AND seq >= next_seq)
       WHERE id = ?1 AND EXISTS (SELECT 1 FROM envelopes WHERE channel_id = ?1 AND seq >= next_seq)`,
    ).bind(channel),
    env.DB.prepare(
      `UPDATE devices SET sent_today = ?3 + CASE WHEN sent_day = ?2 THEN sent_today ELSE 0 END, sent_day = ?2
       WHERE id = ?1`,
    ).bind(device.id, Math.floor(now / DAY), envelopes.length),
    env.DB.prepare(
      "SELECT id, seq FROM envelopes WHERE channel_id = ?1 AND id IN (SELECT value FROM json_each(?2)) ORDER BY seq",
    ).bind(channel, ids),
  ]);
  const numbered = results[3]!.results;
  if (numbered.length < envelopes.length) {
    // The other phone left a moment ago, or it has been away so long that the channel is full.
    const open = await env.DB.prepare("SELECT 1 FROM channels WHERE id = ?1 AND closed_at IS NULL").bind(channel).first();
    throw open ? new Refusal(507, "full") : new Refusal(410, "closed");
  }
  later(wake(env, now, othersIn(env, channel, device.id), urgent));
  return { envelopes: numbered };
}

interface ChannelRow {
  id: string;
  last: number;
  closed: number;
}

interface EnvelopeRow {
  channel_id: string;
  seq: number;
  id: string;
  body: string | null;
  available: number;
}

interface SyncedChannel {
  last: number;
  closed: boolean;
  envelopes: { seq: number; id: string; body?: string }[];
}

/**
 * Everything after the numbers the phone has reached, which also tells the relay what it needn't keep.
 *
 * - A phone gets its own messages back without their bodies, only to learn where they fell.
 * - `last` is the channel's highest number. When it is past what came and `more` is false, something
 *   was deleted before this phone fetched it, and the phone has to compare instead.
 * - `gone` lists channels this phone isn't in any more.
 */
export async function sync(env: Env, device: Device, body: ArrayBuffer) {
  const { cursors } = parseObject(body);
  if (!isObject(cursors)) throw malformed();
  const asked = Object.entries(cursors);
  if (asked.length > MAX_CHANNELS) throw malformed();
  if (!asked.every(([id, seq]) => isRandomId(id) && Number.isSafeInteger(seq) && (seq as number) >= 0)) throw malformed();
  if (asked.length === 0) return { channels: {}, gone: [], more: false };

  const list = JSON.stringify(cursors);
  const [, channelRows, envelopeRows] = await env.DB.batch([
    env.DB.prepare(
      `UPDATE members SET acked_seq = MIN(j.value, c.next_seq - 1)
       FROM json_each(?1) j JOIN channels c ON c.id = j.key
       WHERE members.channel_id = j.key AND members.device_id = ?2 AND members.left_at IS NULL
         AND members.acked_seq < MIN(j.value, c.next_seq - 1)`,
    ).bind(list, device.id),
    env.DB.prepare(
      `SELECT c.id, c.next_seq - 1 AS last, c.closed_at IS NOT NULL AS closed
       FROM json_each(?1) j
       JOIN members m ON m.channel_id = j.key AND m.device_id = ?2 AND m.left_at IS NULL
       JOIN channels c ON c.id = m.channel_id`,
    ).bind(list, device.id),
    env.DB.prepare(
      `WITH waiting AS (
         SELECT e.channel_id, e.seq, CASE WHEN e.sender = ?2 THEN 0 ELSE e.size END AS size
         FROM json_each(?1) j
         JOIN members m ON m.channel_id = j.key AND m.device_id = ?2 AND m.left_at IS NULL
         JOIN envelopes e ON e.channel_id = m.channel_id AND e.seq > j.value
         ORDER BY e.channel_id, e.seq
         LIMIT ?3 + 1
       ), counted AS (
         SELECT channel_id, seq, COUNT(*) OVER () AS available,
                ROW_NUMBER() OVER (ORDER BY channel_id, seq) AS n,
                SUM(size) OVER (ORDER BY channel_id, seq) AS total
         FROM waiting
       )
       SELECT e.channel_id, e.seq, e.id, CASE WHEN e.sender = ?2 THEN NULL ELSE e.body END AS body, w.available
       FROM counted w JOIN envelopes e ON e.channel_id = w.channel_id AND e.seq = w.seq
       WHERE w.n = 1 OR (w.n <= ?3 AND w.total <= ?4)
       ORDER BY e.channel_id, e.seq`,
    ).bind(list, device.id, MAX_SYNC_ENVELOPES, MAX_SYNC_SIZE),
  ]);

  const channels: Record<string, SyncedChannel> = {};
  for (const row of channelRows!.results as ChannelRow[]) {
    channels[row.id] = { last: row.last, closed: row.closed === 1, envelopes: [] };
  }
  const sent = envelopeRows!.results as EnvelopeRow[];
  for (const { channel_id, seq, id, body } of sent) {
    channels[channel_id]!.envelopes.push(body === null ? { seq, id } : { seq, id, body });
  }
  return {
    channels,
    gone: asked.map(([id]) => id).filter((id) => !(id in channels)),
    more: sent.length > 0 && sent[0]!.available > sent.length,
  };
}

/**
 * Remove connection. The channel closes where it stands: nothing more can be posted, and what was
 * already numbered stays for the other phone. That phone leaves too once it has everything, and then
 * the channel and all that was in it are deleted.
 */
export async function leave(env: Env, device: Device, now: number, channel: string) {
  if (!device.channel) throw new Refusal(403, "not_connected");
  await env.DB.batch([
    env.DB.prepare("UPDATE members SET left_at = ?3 WHERE channel_id = ?1 AND device_id = ?2").bind(channel, device.id, now),
    env.DB.prepare("UPDATE channels SET closed_at = ?2 WHERE id = ?1 AND closed_at IS NULL").bind(channel, now),
    ...sweepFinishedChannels(env),
  ]);
  return {};
}
