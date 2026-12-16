package com.traderakshak.broker;

import com.traderakshak.broker.BrokerModels.BrokerAccount;
import com.traderakshak.broker.BrokerModels.BrokerException;
import com.traderakshak.broker.BrokerModels.Candle;
import com.traderakshak.broker.BrokerModels.CandleRequest;
import com.traderakshak.broker.BrokerModels.Interval;

import java.util.List;
import java.util.Set;

/**
 * Historical candles for one symbol over a date range.
 *
 * <p>Indicator calculations are deliberately NOT here. RSI, the stochastic and the volume
 * averages are computed by the application from stored candles, identically whichever broker
 * supplied them; putting them behind a broker interface would let two brokers disagree about the
 * same formula.
 */
public interface HistoricalDataProvider extends BrokerAdapter {

    /** Widths this broker serves natively. Weekly/monthly may be absent and are then folded. */
    Set<Interval> supportedIntervals();

    List<Candle> candles(BrokerAccount account, CandleRequest request) throws BrokerException;

    /**
     * Daily candles of one futures or options contract. Most brokers serve only contracts that
     * have not expired yet; an expired one is an exception, not an empty list.
     */
    default List<Candle> contractDailyCandles(BrokerAccount account, BrokerModels.ContractRef contract,
                                              java.time.LocalDate from, java.time.LocalDate to)
            throws BrokerException {
        throw new BrokerException("CONTRACT-HISTORY-UNSUPPORTED",
            displayName() + " does not provide futures and options history.");
    }

    /**
     * Daily price, volume and open interest of one contract, in one request. An empty list means the
     * contract never traded in these dates; a contract the broker cannot serve is an exception.
     *
     * @param instrumentId this broker's own id of the contract when its option chain gave one, else null
     */
    default List<BrokerModels.ContractBar> contractDailyHistory(BrokerAccount account, BrokerModels.ContractRef contract,
                                                                String instrumentId, java.time.LocalDate from, java.time.LocalDate to)
            throws BrokerException {
        throw new BrokerException("CONTRACT-HISTORY-UNSUPPORTED",
            displayName() + " does not provide futures and options history.");
    }

    /**
     * End-of-day open interest of one futures or options contract, by session date. A day the
     * broker reported no open interest for is absent, never zero.
     */
    default java.util.Map<java.time.LocalDate, Double> contractDailyOpenInterest(
            BrokerAccount account, BrokerModels.ContractRef contract,
            java.time.LocalDate from, java.time.LocalDate to) throws BrokerException {
        throw new BrokerException("CONTRACT-OI-UNSUPPORTED",
            displayName() + " does not provide futures and options open-interest history.");
    }
}
