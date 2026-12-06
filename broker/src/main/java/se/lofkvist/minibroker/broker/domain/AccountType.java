package se.lofkvist.minibroker.broker.domain;

// Matches the CHECK constraint on accounts.account_type.
public enum AccountType {
    CUSTOMER, // a customer's account
    EXTERNAL, // the outside world: the bank (cash) and Euroclear (shares); exactly one
    BROKER // the broker's own money, e.g. fees earned
}
