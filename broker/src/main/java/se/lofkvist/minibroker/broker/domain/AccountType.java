package se.lofkvist.minibroker.broker.domain;

// Matches the CHECK constraint on accounts.account_type.
public enum AccountType {
    CUSTOMER,
    EXTERNAL, // the bank (cash) and Euroclear (shares); exactly one exists
    BROKER
}
