-- Everything the relay keeps. Times are milliseconds since 1970. Ids are made on the phones.

-- A phone: its public signing key, whose hash is its id, and how to wake it.
CREATE TABLE devices (
  id TEXT PRIMARY KEY,
  sign_key TEXT NOT NULL,
  push_kind TEXT,
  push_token TEXT,
  created_at INTEGER NOT NULL,
  last_seen_at INTEGER NOT NULL,
  sent_day INTEGER NOT NULL DEFAULT 0,
  sent_today INTEGER NOT NULL DEFAULT 0
) WITHOUT ROWID;

-- A QR or link, until it is answered. `join_blob` is sealed to the phone that made the invite.
CREATE TABLE invites (
  id TEXT PRIMARY KEY,
  creator TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  state TEXT NOT NULL CHECK (state IN ('open', 'joined', 'accepted', 'declined', 'cancelled')),
  joiner TEXT,
  joined_at INTEGER,
  channel_id TEXT,
  join_blob TEXT
) WITHOUT ROWID;
CREATE INDEX invites_by_creator ON invites (creator);

-- One shared ledger between two phones. `stored` is the size of the bodies waiting in it.
CREATE TABLE channels (
  id TEXT PRIMARY KEY,
  next_seq INTEGER NOT NULL DEFAULT 1,
  stored INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  closed_at INTEGER
) WITHOUT ROWID;
CREATE INDEX channels_closed ON channels (closed_at) WHERE closed_at IS NOT NULL;

-- `acked_seq` is the last message this phone says it has applied.
CREATE TABLE members (
  channel_id TEXT NOT NULL,
  device_id TEXT NOT NULL,
  acked_seq INTEGER NOT NULL DEFAULT 0,
  left_at INTEGER,
  PRIMARY KEY (channel_id, device_id)
) WITHOUT ROWID;
CREATE INDEX members_by_device ON members (device_id);

-- The sealed messages, numbered without gaps. A body is Base64 text, which the relay never opens.
CREATE TABLE envelopes (
  channel_id TEXT NOT NULL,
  seq INTEGER NOT NULL,
  id TEXT NOT NULL,
  sender TEXT NOT NULL,
  size INTEGER NOT NULL,
  created_at INTEGER NOT NULL,
  body TEXT NOT NULL,
  PRIMARY KEY (channel_id, seq),
  UNIQUE (channel_id, id)
) WITHOUT ROWID;
