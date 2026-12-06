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
}
