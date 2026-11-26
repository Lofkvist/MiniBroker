package se.lofkvist.minibroker.engine;

public record Trade(long tradeId,
                long buyOrderId,
                long buyAccountId,
                long sellOrderId,
                long sellAccountId,
                long price,
                long quantity) {
};