package se.lofkvist.minibroker.broker.api;

import java.io.IOException;
import java.net.URI;
import java.sql.SQLException;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import se.lofkvist.minibroker.broker.Broker;
import se.lofkvist.minibroker.broker.domain.OrderRequest;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;

// Placing and cancelling a customer's orders. The account comes from the path, never the body.
@RestController
@RequestMapping("/accounts/{accountId}/orders")
class OrderController {

    private final Broker broker;

    OrderController(Broker broker) {
        this.broker = broker;
    }

    // price is in öre and null for MARKET orders.
    record PlaceOrderRequest(String clientOrderId, String symbol, Side side, OrderType orderType,
            Long price, long quantity) {
    }

    record OrderCreated(long orderId) {
    }

    @PostMapping
    ResponseEntity<OrderCreated> placeOrder(@PathVariable long accountId, @RequestBody PlaceOrderRequest request)
            throws SQLException, IOException {
        long orderId = broker.placeOrder(new OrderRequest(accountId, request.clientOrderId(), request.symbol(),
                request.side(), request.orderType(), request.price(), request.quantity()));
        return ResponseEntity.created(URI.create("/accounts/" + accountId + "/orders/" + orderId))
                .body(new OrderCreated(orderId));
    }

    @DeleteMapping("/{orderId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancelOrder(@PathVariable long accountId, @PathVariable long orderId) throws SQLException, IOException {
        broker.cancelOrder(accountId, orderId);
    }
}
