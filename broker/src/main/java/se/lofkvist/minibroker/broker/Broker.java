package se.lofkvist.minibroker.broker;

import java.util.HashMap;
import java.util.Map;

public class Broker {
    private final Map<Long, Account> accounts = new HashMap<>();

    Broker() {

    };

    void createAccount(long accountId, long ca) {

    };

    void placeOrder() {
    };

    void cancelOrder() {
    };

    void onTrade() {
    };
}
