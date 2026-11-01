CREATE TABLE reports (
  id TEXT PRIMARY KEY,
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  version TEXT NOT NULL,
  provider TEXT,
  model TEXT,
  mode TEXT,
  body TEXT,
  attempted TEXT NOT NULL,
  result TEXT NOT NULL,
  reason TEXT NOT NULL,
  workaround TEXT,
  repro TEXT
);
