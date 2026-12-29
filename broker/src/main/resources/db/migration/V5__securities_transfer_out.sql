-- Shares leaving the broker, e.g. moved to another broker via Euroclear. Booked like a
-- withdrawal: customer -quantity, EXTERNAL +quantity, in the shares' symbol.

-- Allow the new transaction type.
ALTER TABLE ledger_transactions
    DROP CONSTRAINT ledger_transactions_type_valid,
    ADD CONSTRAINT ledger_transactions_type_valid
        CHECK (type IN ('DEPOSIT', 'WITHDRAWAL', 'SECURITIES_TRANSFER_IN', 'SECURITIES_TRANSFER_OUT',
                        'TRADE', 'FEE'));

-- A transfer out carries Euroclear's transfer id, like a transfer in.
ALTER TABLE ledger_transactions
    DROP CONSTRAINT ledger_transactions_external_reference_iff_external_transfer,
    ADD CONSTRAINT ledger_transactions_external_reference_iff_external_transfer
        CHECK ((type IN ('DEPOSIT', 'WITHDRAWAL', 'SECURITIES_TRANSFER_IN', 'SECURITIES_TRANSFER_OUT'))
               = (external_reference IS NOT NULL));
