-- Triage state, set by hand or by an agent with cf d1 query.
ALTER TABLE reports ADD COLUMN status TEXT NOT NULL DEFAULT 'new'
  CHECK (status IN ('new', 'confirmed', 'duplicate', 'not-a-bug', 'fixed'));
ALTER TABLE reports ADD COLUMN duplicate_of TEXT REFERENCES reports(id);
ALTER TABLE reports ADD COLUMN fixed_in TEXT;
ALTER TABLE reports ADD COLUMN note TEXT;
