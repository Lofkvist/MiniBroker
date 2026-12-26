package se.lofkvist.minibroker.broker.domain;

import java.util.List;

// An account with its positions, read together so they are consistent with each other.
public record AccountView(Account account, List<Position> positions) {
}