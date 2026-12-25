package se.lofkvist.minibroker.broker;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import javax.sql.DataSource;

import se.lofkvist.minibroker.broker.domain.OrderRow;
import se.lofkvist.minibroker.broker.repository.AccountRepository;
import se.lofkvist.minibroker.broker.repository.OrderRepository;
import se.lofkvist.minibroker.broker.repository.PositionRepository;
import se.lofkvist.minibroker.broker.repository.TradeRepository;
import se.lofkvist.minibroker.engine.OrderStatus;
import se.lofkvist.minibroker.engine.Sequencer;
import se.lofkvist.minibroker.engine.Side;
import se.lofkvist.minibroker.engine.Trade;
import se.lofkvist.minibroker.engine.journal.JournalRecord;

// Brings the database level with the engine after Replay, at startup, before the broker
// accepts requests. The journal is the truth: every input reached it before the engine,
// and the database only after, so the database can only be behind. The one exception
// is an order stored by placeOrder that never reached the journal.
//
// Every step first checks whether it was already done, so a crash during reconcile, or
// running it twice, books nothing twice:
//   trade         a trades row with its trade_id exists
//   placed order  its sequence is stored; finishOrder stores it last
//   cancel        the order is CANCELLED; applyCancel stores it with the release
//   rejection     the order is REJECTED, stored with the release
//
// Each step commits on its own, as in placeOrder and cancelOrder.
class Reconciler {

    private final DataSource dataSource;
    private final Broker broker;
    private final AccountRepository accountRepository;
    private final PositionRepository positionRepository;
    private final OrderRepository orderRepository;
    private final TradeRepository tradeRepository;

    Reconciler(DataSource dataSource, Broker broker, AccountRepository accountRepository,
            PositionRepository positionRepository, OrderRepository orderRepository,
            TradeRepository tradeRepository) {
        this.dataSource = dataSource;
        this.broker = broker;
        this.accountRepository = accountRepository;
        this.positionRepository = positionRepository;
        this.orderRepository = orderRepository;
        this.tradeRepository = tradeRepository;
    }

    // records and results are Replay's input and output: results.get(i) is the engine's
    // answer to records.get(i). Processed in sequence order, the order the engine saw them.
    void reconcile(List<JournalRecord> records, List<Sequencer.Result> results) throws SQLException {
        if (records.size() != results.size()) {
            throw new IllegalArgumentException(
                    "Replay returned " + results.size() + " results for " + records.size() + " journal records");
        }

        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);

            for (int i = 0; i < records.size(); i++) {
                switch (records.get(i)) {
                    case JournalRecord.NewOrder o -> reconcileOrder(conn, o, (Sequencer.OrderResult) results.get(i));
                    case JournalRecord.Cancel c -> reconcileCancel(conn, c, (Sequencer.CancelResult) results.get(i));
                }
            }

            // After the loop every journaled order has its sequence, so an order still
            // without one never reached the journal.
            rejectUnjournaledOrders(conn);
        }
    }

    // Books whatever placeOrder did not get to for an order the engine processed.
    private void reconcileOrder(Connection conn, JournalRecord.NewOrder record, Sequencer.OrderResult result)
            throws SQLException {
        // placeOrder stores the row before journaling, so a journaled order always has one.
        OrderRow orderRow = orderRepository.findById(conn, record.orderId())
                .orElseThrow(() -> new IllegalStateException(
                        "Journaled order " + record.orderId() + " has no orders row"));

        if (orderRow.sequence() != null) {
            return;
        }

        // A failure stops startup: the broker must not run on a half-reconciled database.
        for (Trade trade : result.trades()) {
            if (tradeRepository.exists(conn, trade.tradeId())) {
                continue;
            }
            try {
                broker.onTrade(conn, trade);
                conn.commit();
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }

        try {
            broker.finishOrder(conn, orderRow, result);
            conn.commit();
        } catch (SQLException | RuntimeException e) {
            conn.rollback();
            throw e;
        }
    }

    // Books a cancel the engine made but cancelOrder did not get to store.
    private void reconcileCancel(Connection conn, JournalRecord.Cancel record, Sequencer.CancelResult result)
            throws SQLException {
        if (result.cancelledQuantity().isEmpty()) {
            return;
        }

        OrderRow orderRow = orderRepository.findById(conn, record.orderId())
                .orElseThrow(() -> new IllegalStateException(
                        "Journaled order " + record.orderId() + " has no orders row"));
        if (orderRow.status() == OrderStatus.CANCELLED) {
            return;
        }

        try {
            broker.applyCancel(conn, orderRow, result.cancelledQuantity().getAsLong());
            conn.commit();
        } catch (SQLException | RuntimeException e) {
            conn.rollback();
            throw e;
        }
    }

    // Rejects orders that placeOrder stored and reserved for, but that never reached the
    // journal. The engine never saw them, so they never traded.
    // A rejected order keeps sequence NULL, so only NEW ones are fetched: a second run
    // must not release the reservation again.
    private void rejectUnjournaledOrders(Connection conn) throws SQLException {
        for (OrderRow orderRow : orderRepository.findNewWithoutSequence(conn)) {
            try {
                // The whole reservation, as placeOrder made it.
                if (orderRow.side() == Side.BUY) {
                    accountRepository.adjustReservedCash(conn, orderRow.accountId(),
                            -Math.multiplyExact(orderRow.price(), orderRow.quantity()));
                } else {
                    positionRepository.adjustReservedQuantity(conn, orderRow.accountId(), orderRow.symbol(),
                            -orderRow.quantity());
                }

                orderRepository.updateStatus(conn, orderRow.orderId(), OrderStatus.REJECTED);

                conn.commit();
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }
    }
}
