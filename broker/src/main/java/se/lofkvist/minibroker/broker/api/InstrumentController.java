package se.lofkvist.minibroker.broker.api;

import java.net.URI;
import java.sql.SQLException;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import se.lofkvist.minibroker.broker.Broker;
import se.lofkvist.minibroker.broker.domain.Instrument;
import se.lofkvist.minibroker.broker.domain.InstrumentStatus;

// Instruments: listing them for trading and reading them. Listing is an operator task; there is
// no authentication yet.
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

    // tickSize is in öre, lotSize in shares.
    record InstrumentResponse(String symbol, String name, long tickSize, long lotSize, InstrumentStatus status) {
    }

    @PostMapping
    ResponseEntity<InstrumentCreated> create(@RequestBody CreateInstrumentRequest request) throws SQLException {
        broker.createInstrument(request.symbol(), request.name(), request.tickSize(), request.lotSize());
        return ResponseEntity.created(URI.create("/instruments/" + request.symbol()))
                .body(new InstrumentCreated(request.symbol()));
    }

    @GetMapping("/{symbol}")
    InstrumentResponse getInstrument(@PathVariable String symbol) throws SQLException {
        Instrument instrument = broker.getInstrument(symbol);
        return new InstrumentResponse(instrument.symbol(), instrument.name(), instrument.tickSize(),
                instrument.lotSize(), instrument.status());
    }
}
