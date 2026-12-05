CREATE TABLE schema_migrations (
  version TEXT PRIMARY KEY,
  applied_at TEXT NOT NULL
);

CREATE TABLE settings (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL
);

CREATE TABLE google_credentials (
  id INTEGER PRIMARY KEY CHECK (id = 1),
  access_token TEXT,
  refresh_token TEXT,
  expires_at INTEGER,
  email TEXT,
  scope TEXT,
  updated_at TEXT NOT NULL
);

CREATE TABLE chats (
  id TEXT PRIMARY KEY,
  title TEXT NOT NULL DEFAULT 'Новый чат',
  created_at TEXT NOT NULL,
  last_active_at TEXT NOT NULL
);

CREATE TABLE messages (
  id TEXT PRIMARY KEY,
  chat_id TEXT NOT NULL REFERENCES chats(id) ON DELETE CASCADE,
  role TEXT NOT NULL CHECK (role IN ('user', 'assistant', 'system')),
  content TEXT NOT NULL,
  created_at TEXT NOT NULL
);
CREATE INDEX idx_messages_chat ON messages(chat_id, created_at);

CREATE TABLE proposed_actions (
  id TEXT PRIMARY KEY,
  chat_id TEXT NOT NULL REFERENCES chats(id) ON DELETE CASCADE,
  message_id TEXT REFERENCES messages(id),
  status TEXT NOT NULL CHECK (status IN ('pending', 'approved', 'rejected', 'failed')),
  domain TEXT NOT NULL CHECK (domain IN ('calendar', 'tasks')),
  title TEXT NOT NULL,
  fields_json TEXT NOT NULL,
  tool_name TEXT NOT NULL,
  tool_args_json TEXT NOT NULL,
  error TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_actions_chat ON proposed_actions(chat_id, status);

CREATE TABLE usage_events (
  id TEXT PRIMARY KEY,
  created_at TEXT NOT NULL,
  source TEXT NOT NULL CHECK (source IN ('stt', 'jev', 'llm')),
  model TEXT NOT NULL,
  input_tokens INTEGER NOT NULL DEFAULT 0,
  output_tokens INTEGER NOT NULL DEFAULT 0,
  audio_seconds REAL,
  cost_rub REAL NOT NULL DEFAULT 0,
  chat_id TEXT REFERENCES chats(id) ON DELETE SET NULL
);
CREATE INDEX idx_usage_created ON usage_events(created_at);

CREATE TABLE context_cache (
  chat_id TEXT PRIMARY KEY REFERENCES chats(id) ON DELETE CASCADE,
  level INTEGER NOT NULL CHECK (level IN (0, 1, 2)),
  intent TEXT,
  target_lists_json TEXT NOT NULL DEFAULT '[]',
  estimated_tokens INTEGER NOT NULL DEFAULT 0,
  updated_at TEXT NOT NULL
);

INSERT INTO settings (key, value) VALUES ('llm_model', '');
INSERT INTO settings (key, value) VALUES ('stt_model', '');
INSERT INTO settings (key, value) VALUES ('max_context_tokens', '');
INSERT INTO settings (key, value) VALUES ('cache_ttl_sec', '');