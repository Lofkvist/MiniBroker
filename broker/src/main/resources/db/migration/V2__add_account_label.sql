-- A human-readable label for an account ("ISK", "Bank deposits"). Not unique, and not the owner's name.
-- NOT NULL without a default only works while the table is empty; with existing rows, add a default first.
ALTER TABLE accounts
    ADD COLUMN label TEXT NOT NULL,
    ADD CONSTRAINT accounts_label_not_blank CHECK (btrim(label) <> '');
