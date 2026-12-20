/** Every limit in one place. Sizes are in characters of Base64 text, which is what is stored. */

export const MINUTE = 60_000;
export const DAY = 24 * 60 * MINUTE;

/** How far a phone's clock may be from this one. */
export const CLOCK_DRIFT = 5 * MINUTE;

/** A 64 KB message once it is sealed and written as Base64, with a little to spare. */
export const MAX_BODY = 90_000;
/**
 * The most one request may carry. The free plan gives a request 10 ms of CPU, and the size of the
 * bodies is what uses it: on relay-dev a 1 MB post took 13 ms, and 21 at worst.
 */
export const MAX_POST_ENVELOPES = 32;
export const MAX_POST_SIZE = 131_072;
export const MAX_SYNC_ENVELOPES = 256;
export const MAX_SYNC_SIZE = 262_144;
export const MAX_JOIN_BLOB = 8_192;

/** The whole request, JSON included, for a post and for anything else. */
export const MAX_POST_REQUEST = MAX_POST_SIZE + 16_384;
export const MAX_REQUEST = 32_768;

export const MAX_SENT_A_DAY = 2_000;
export const MAX_INVITES_A_DAY = 20;
export const MAX_CHANNELS = 200;
export const MAX_STORED = 10 * 1_048_576;

export const MIN_INVITE_SECONDS = 60;
export const MAX_INVITE_SECONDS = 24 * 60 * 60;

/** How long Google is waited for, after the phone that sent something has its answer. */
export const GOOGLE_PATIENCE = 10_000;

/** How long things are kept when nobody comes for them. */
export const KEEP_ENVELOPES = 30 * DAY;
export const KEEP_CLOSED_CHANNELS = 30 * DAY;
export const KEEP_JOINED_INVITES = 7 * DAY;
export const KEEP_IDLE_DEVICES = 7 * DAY;
export const KEEP_UNSEEN_DEVICES = 180 * DAY;
