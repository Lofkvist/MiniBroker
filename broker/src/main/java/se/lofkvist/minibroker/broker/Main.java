package se.lofkvist.minibroker.broker;

import se.lofkvist.minibroker.engine.Order;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;

public class Main {
    public static void main(String[] args) {
        // Two accounts
        Account acc0 = new Account(0, 200000);
        Account acc1 = new Account(1, 400000);

        // Four orders
        Order ord0 = new Order(0, 0, Side.BUY, OrderType.IOC, 40, 5, 0);
        Order ord1 = new Order(1, 0, Side.BUY, OrderType.LIMIT, 35, 2, 1);
        Order ord2 = new Order(2, 1, Side.SELL, OrderType.LIMIT, 35, 10, 2);
        Order ord3 = new Order(3, 1, Side.SELL, OrderType.LIMIT, 50, 2, 3);
    }
}
