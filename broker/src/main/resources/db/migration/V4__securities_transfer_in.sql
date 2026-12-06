-- Shares entering the broker from outside, e.g. moved from another broker via Euroclear.
-- Booked like a deposit: EXTERNAL -quantity, customer +quantity, in the shares' symbol.
-- EXTERNAL gets no positions row; its share balance is the sum of its ledger entries.

-- Allow the new transaction type.
ALTER TABLE ledger_transactions
    DROP CONSTRAINT ledger_transactions_type_valid,
    ADD CONSTRAINT ledger_transactions_type_valid
        CHECK (type IN ('DEPOSIT', 'WITHDRAWAL', 'SECURITIES_TRANSFER_IN', 'TRADE', 'FEE'));

-- A transfer carries the outside party's reference (Euroclear's transfer id), like a
-- bank payment does, so it is required for it too.
ALTER TABLE ledger_transactions
    DROP CONSTRAINT ledger_transactions_external_reference_iff_bank_transfer,
    ADD CONSTRAINT ledger_transactions_external_reference_iff_external_transfer
        CHECK ((type IN ('DEPOSIT', 'WITHDRAWAL', 'SECURITIES_TRANSFER_IN')) = (external_reference IS NOT NULL));
