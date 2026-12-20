-- Google's permission to send, which lasts an hour. It is kept so that it isn't asked for with every message.
CREATE TABLE kept (
  name TEXT PRIMARY KEY,
  value TEXT NOT NULL,
  expires_at INTEGER NOT NULL
) WITHOUT ROWID;
