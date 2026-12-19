import {
  DAY,
  KEEP_CLOSED_CHANNELS,
  KEEP_ENVELOPES,
  KEEP_IDLE_DEVICES,
  KEEP_JOINED_INVITES,
  KEEP_UNSEEN_DEVICES,
} from "./limits";

const FINISHED = `SELECT id FROM channels c WHERE c.closed_at IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM members m WHERE m.channel_id = c.id AND m.left_at IS NULL)`;

/** Deletes every closed channel that both phones have left. The channel's own row goes last. */
export function sweepFinishedChannels(env: Env): D1PreparedStatement[] {
  return [
    env.DB.prepare(`DELETE FROM envelopes WHERE channel_id IN (${FINISHED})`),
    env.DB.prepare(
      `DELETE FROM channels WHERE closed_at IS NOT NULL
       AND NOT EXISTS (SELECT 1 FROM members m WHERE m.channel_id = channels.id AND m.left_at IS NULL)`,
    ),
    env.DB.prepare("DELETE FROM members WHERE left_at IS NOT NULL AND channel_id NOT IN (SELECT id FROM channels)"),
  ];
}

/**
 * Once a day. A message goes when every phone in the channel has applied it, or after 30 days. Nobody's
 * unread message goes before that.
 */
export async function cleanup(env: Env, now: number): Promise<void> {
  const run = (sql: string, ...values: unknown[]) => env.DB.prepare(sql).bind(...values);
  await env.DB.batch([
    // A phone not seen for 180 days leaves its channels, and one nobody came back to is left by all.
    run(
      `UPDATE members SET left_at = ?1 WHERE left_at IS NULL
       AND device_id IN (SELECT id FROM devices WHERE last_seen_at < ?2)`,
      now,
      now - KEEP_UNSEEN_DEVICES,
    ),
    run(
      `UPDATE channels SET closed_at = ?1 WHERE closed_at IS NULL
       AND EXISTS (SELECT 1 FROM members m WHERE m.channel_id = channels.id AND m.left_at IS NOT NULL)`,
      now,
    ),
    run(
      `UPDATE members SET left_at = ?1 WHERE left_at IS NULL
       AND channel_id IN (SELECT id FROM channels WHERE closed_at < ?2)`,
      now,
      now - KEEP_CLOSED_CHANNELS,
    ),
    ...sweepFinishedChannels(env),

    run(
      `DELETE FROM envelopes WHERE created_at < ?1 OR seq <= (
         SELECT MIN(m.acked_seq) FROM members m WHERE m.channel_id = envelopes.channel_id AND m.left_at IS NULL)`,
      now - KEEP_ENVELOPES,
    ),
    run(
      `UPDATE channels SET stored = (SELECT COALESCE(SUM(size), 0) FROM envelopes e WHERE e.channel_id = channels.id)
       WHERE stored <> (SELECT COALESCE(SUM(size), 0) FROM envelopes e WHERE e.channel_id = channels.id)`,
    ),

    // Kept a day past the end, so a phone that asks late still hears what happened.
    run(
      `DELETE FROM invites WHERE (joined_at IS NULL AND expires_at < ?1) OR joined_at < ?2`,
      now - DAY,
      now - KEEP_JOINED_INVITES,
    ),
    run(
      `DELETE FROM devices WHERE last_seen_at < ?1
       AND NOT EXISTS (SELECT 1 FROM members m WHERE m.device_id = devices.id AND m.left_at IS NULL)
       AND NOT EXISTS (SELECT 1 FROM invites i WHERE i.creator = devices.id OR i.joiner = devices.id)`,
      now - KEEP_IDLE_DEVICES,
    ),
  ]);
}
