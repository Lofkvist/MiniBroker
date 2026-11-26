package se.lofkvist.minibroker.engine;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.TreeMap;

public class OrderBook {

    private final String symbol;
    // price -> queue of orders at that price
    private final TreeMap<Long, ArrayDeque<Order>> bids = new TreeMap<>(Collections.reverseOrder()); // highest first
    private final TreeMap<Long, ArrayDeque<Order>> asks = new TreeMap<>();

    public OrderBook(String symbol) {
        this.symbol = symbol;
    }
}
