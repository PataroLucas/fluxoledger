CREATE TABLE batches (
 id UUID PRIMARY KEY,
 source TEXT NOT NULL CHECK (source IN ('EXTERNAL','INTERNAL')),
 digest CHAR(64) NOT NULL,
 parser_version INTEGER NOT NULL,
 format TEXT NOT NULL,
 file_name TEXT NOT NULL,
 row_count INTEGER NOT NULL CHECK (row_count >= 0),
 created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
 UNIQUE(source,digest,parser_version,format)
);
CREATE TABLE batch_rows (
 batch_id UUID NOT NULL REFERENCES batches(id),
 position INTEGER NOT NULL CHECK(position > 0),
 external_id TEXT,
 transaction_id TEXT,
 reference TEXT,
 transaction_date DATE,
 transaction_type TEXT,
 currency CHAR(3),
 amount NUMERIC(36,18),
 valid BOOLEAN NOT NULL,
 status TEXT NOT NULL CHECK(status IN ('VALID','INVALID','DUPLICATE','DUPLICATE_CONFLICT')),
 error_code TEXT,
 duplicate_of INTEGER,
 row_hash CHAR(64) NOT NULL,
 PRIMARY KEY(batch_id,position),
 FOREIGN KEY(batch_id,duplicate_of) REFERENCES batch_rows(batch_id,position)
);
CREATE UNIQUE INDEX batch_rows_canonical_id_idx ON batch_rows(batch_id,external_id)
 WHERE valid AND status='VALID' AND external_id IS NOT NULL;
CREATE INDEX batch_rows_lookup_idx ON batch_rows(batch_id,external_id,position);
CREATE TABLE runs (
 id UUID PRIMARY KEY,
 external_batch UUID NOT NULL REFERENCES batches(id),
 internal_batch UUID NOT NULL REFERENCES batches(id),
 rule_version INTEGER NOT NULL,
 previous_run UUID REFERENCES runs(id),
 report_json JSONB,
 created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
 CHECK(external_batch<>internal_batch),
 UNIQUE(external_batch,internal_batch,rule_version)
);
CREATE TABLE results (
 run_id UUID NOT NULL REFERENCES runs(id),
 ordinal INTEGER NOT NULL CHECK(ordinal > 0),
 status TEXT NOT NULL,
 match_method TEXT,
 reasons TEXT[] NOT NULL DEFAULT '{}',
 delta NUMERIC(36,18),
 PRIMARY KEY(run_id,ordinal)
);
CREATE TABLE result_members (
 run_id UUID NOT NULL,
 ordinal INTEGER NOT NULL,
 batch_id UUID NOT NULL,
 position INTEGER NOT NULL,
 side TEXT NOT NULL CHECK(side IN ('EXTERNAL','INTERNAL')),
 PRIMARY KEY(run_id,batch_id,position),
 FOREIGN KEY(run_id,ordinal) REFERENCES results(run_id,ordinal),
 FOREIGN KEY(batch_id,position) REFERENCES batch_rows(batch_id,position)
);
CREATE TABLE run_totals (
 run_id UUID NOT NULL REFERENCES runs(id),
 side TEXT NOT NULL CHECK(side IN ('EXTERNAL','INTERNAL')),
 currency CHAR(3) NOT NULL,
 record_count INTEGER NOT NULL,
 deposits NUMERIC(36,18) NOT NULL,
 withdrawals NUMERIC(36,18) NOT NULL,
 net NUMERIC(36,18) NOT NULL,
 PRIMARY KEY(run_id,side,currency)
);
