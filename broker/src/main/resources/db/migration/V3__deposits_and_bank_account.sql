-- The bank's payment id for money moving in or out (DEPOSIT, WITHDRAWAL).
-- UNIQUE means the same bank payment can only be credited once.
-- Required for deposits and withdrawals, and empty for every other type.
ALTER TABLE ledger_transactions
    ADD COLUMN external_reference TEXT,
    ADD CONSTRAINT ledger_transactions_external_reference_unique UNIQUE (external_reference),
    ADD CONSTRAINT ledger_transactions_external_reference_iff_bank_transfer
        CHECK ((type IN ('DEPOSIT', 'WITHDRAWAL')) = (external_reference IS NOT NULL)),
    ADD CONSTRAINT ledger_transactions_external_reference_not_blank
        CHECK (btrim(external_reference) <> '');

-- At most one EXTERNAL account: it mirrors the broker's single client funds bank account.
-- A partial unique index: it only covers rows WHERE account_type = 'EXTERNAL'.
CREATE UNIQUE INDEX accounts_one_external_account ON accounts (account_type)
    WHERE account_type = 'EXTERNAL';

-- The EXTERNAL account itself. Every deposit and withdrawal has it as the other side.
INSERT INTO accounts (account_type, label, cash, reserved_cash)
VALUES ('EXTERNAL', 'Bank', 0, 0);
