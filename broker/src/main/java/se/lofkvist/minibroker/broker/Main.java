package se.lofkvist.minibroker.broker;

import java.time.Instant;

import se.lofkvist.minibroker.engine.Order;
import se.lofkvist.minibroker.engine.OrderStatus;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;

public class Main {
    public static void main(String[] args) {
        // Two accounts
        Account acc0 = new Account(0, AccountType.CUSTOMER, 200000, 0, Instant.now());
        Account acc1 = new Account(1, AccountType.CUSTOMER, 400000, 0, Instant.now());

        // Four orders
        Order ord0 = new Order(0, 0, "c0", "VOLV-B", Side.BUY, OrderType.IOC, 40, 5, 5, 0, OrderStatus.NEW, Instant.now());
        Order ord1 = new Order(1, 0, "c1", "VOLV-B", Side.BUY, OrderType.LIMIT, 35, 2, 2, 1, OrderStatus.NEW, Instant.now());
        Order ord2 = new Order(2, 1, "c2", "VOLV-B", Side.SELL, OrderType.LIMIT, 35, 10, 10, 2, OrderStatus.NEW, Instant.now());
        Order ord3 = new Order(3, 1, "c3", "VOLV-B", Side.SELL, OrderType.LIMIT, 50, 2, 2, 3, OrderStatus.NEW, Instant.now());
    }
}
