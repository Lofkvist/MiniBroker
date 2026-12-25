package se.lofkvist.minibroker.broker.api;

import java.net.URI;
import java.sql.SQLException;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import se.lofkvist.minibroker.broker.Broker;

// Listing instruments for trading. An operator task: there is no authentication yet.
@RestController
@RequestMapping("/instruments")
class InstrumentController {

    private final Broker broker;

    InstrumentController(Broker broker) {
        this.broker = broker;
    }

    // tickSize is in öre, lotSize in shares.
    record CreateInstrumentRequest(String symbol, String name, long tickSize, long lotSize) {
    }

    record InstrumentCreated(String symbol) {
    }

    @PostMapping
    ResponseEntity<InstrumentCreated> create(@RequestBody CreateInstrumentRequest request) throws SQLException {
        broker.createInstrument(request.symbol(), request.name(), request.tickSize(), request.lotSize());
        return ResponseEntity.created(URI.create("/instruments/" + request.symbol()))
                .body(new InstrumentCreated(request.symbol()));
    }
}
