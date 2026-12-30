package se.lofkvist.minibroker.broker.domain;

// Matches the CHECK constraint on users.role, and the "role" claim of a token.
public enum Role {
    CUSTOMER, // owns accounts and trades in them
    OPERATOR // creates instruments; owns no accounts
}
