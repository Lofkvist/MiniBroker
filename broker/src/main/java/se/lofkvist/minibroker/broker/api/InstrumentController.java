package se.lofkvist.minibroker.broker.api;

import java.net.URI;
import java.sql.SQLException;
import java.util.List;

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
import se.lofkvist.minibroker.engine.OrderBook.BookSnapshot;
import se.lofkvist.minibroker.engine.OrderBook.PriceLevel;

// Instruments: listing them for trading, reading them, and their order books. Listing is an
// operator task; there is no authentication yet.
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

    // price is in öre. quantity is the open quantity at that price, summed over its orders.
    record PriceLevelResponse(long price, long quantity) {
    }

    record BookResponse(String symbol, List<PriceLevelResponse> bids, List<PriceLevelResponse> asks) {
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

    // Bids highest price first, asks lowest first.
    @GetMapping("/{symbol}/book")
    BookResponse getBook(@PathVariable String symbol) throws SQLException {
        BookSnapshot book = broker.getBook(symbol);
        return new BookResponse(book.symbol(), levels(book.bids()), levels(book.asks()));
    }

    private static List<PriceLevelResponse> levels(List<PriceLevel> levels) {
        return levels.stream().map(level -> new PriceLevelResponse(level.price(), level.quantity())).toList();
    }
}
