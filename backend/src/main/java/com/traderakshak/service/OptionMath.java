package com.traderakshak.service;

/**
 * Implied volatility and Greeks of a European option (every NSE stock option is one), by the
 * generalised Black-Scholes formula. The forward price carries dividends and the cost of holding the
 * share, so the future of the same expiry is the best input when there is one.
 */
final class OptionMath {

    private OptionMath() {}

    /** IV in percent a year. Delta and gamma per rupee of the share, theta per calendar day, vega per 1 point of IV. */
    record Greeks(double iv, double delta, double gamma, double theta, double vega) {}

    private static final double MIN_VOL = 0.01, MAX_VOL = 5;
    /** Below this many rupees per point of IV, one price tick moves the answer by more than 5 points. */
    private static final double MIN_VEGA = 0.01;

    /**
     * @param spot    the share price at the moment the option price was taken
     * @param forward the price for delivery on the expiry day
     * @param years   time left to expiry
     * @param rate    yearly interest rate, 0.05 for 5%
     * @return null when the price cannot have come from this formula, or says too little about volatility
     */
    static Greeks of(boolean call, double price, double spot, double forward, double strike, double years, double rate) {
        if (!(price > 0 && spot > 0 && forward > 0 && strike > 0 && years > 0)) return null;
        double df = Math.exp(-rate * years);
        double floor = df * Math.max(call ? forward - strike : strike - forward, 0), cap = df * (call ? forward : strike);
        if (price <= floor || price >= cap) return null;
        double lo = MIN_VOL, hi = MAX_VOL;
        if (price(call, forward, strike, years, df, lo) > price || price(call, forward, strike, years, df, hi) < price) return null;
        for (int i = 0; i < 80; i++) {
            double mid = (lo + hi) / 2;
            if (price(call, forward, strike, years, df, mid) < price) lo = mid; else hi = mid;
        }
        double v = (lo + hi) / 2, rt = Math.sqrt(years);
        double d1 = (Math.log(forward / strike) + v * v * years / 2) / (v * rt), d2 = d1 - v * rt, pdf = Math.exp(-d1 * d1 / 2) / Math.sqrt(2 * Math.PI);
        double vega = df * forward * pdf * rt / 100;
        if (vega < MIN_VEGA) return null;
        double sign = call ? 1 : -1, carry = Math.log(forward / spot) / years;
        double delta = sign * df * forward / spot * cdf(sign * d1);
        double gamma = df * forward / spot * pdf / (spot * v * rt);
        double theta = (-df * forward * pdf * v / (2 * rt) - sign * (carry - rate) * df * forward * cdf(sign * d1)
            - sign * rate * strike * df * cdf(sign * d2)) / 365;
        return new Greeks(v * 100, delta, gamma, theta, vega);
    }

    static double price(boolean call, double forward, double strike, double years, double df, double vol) {
        double s = vol * Math.sqrt(years), d1 = (Math.log(forward / strike) + s * s / 2) / s, sign = call ? 1 : -1;
        return df * sign * (forward * cdf(sign * d1) - strike * cdf(sign * (d1 - s)));
    }

    /** Normal distribution (Hart's approximation as given by West, 2005), exact to about 14 digits. */
    static double cdf(double x) {
        double a = Math.abs(x), c;
        if (a > 37) return x > 0 ? 1 : 0;
        double e = Math.exp(-a * a / 2);
        if (a < 7.07106781186547) {
            double n = (((((3.52624965998911e-02 * a + 0.700383064443688) * a + 6.37396220353165) * a + 33.912866078383) * a + 112.079291497871) * a
                + 221.213596169931) * a + 220.206867912376;
            double d = ((((((8.83883476483184e-02 * a + 1.75566716318264) * a + 16.064177579207) * a + 86.7807322029461) * a + 296.564248779674) * a
                + 637.333633378831) * a + 793.826512519948) * a + 440.413735824752;
            c = e * n / d;
        } else {
            c = e / (a + 1 / (a + 2 / (a + 3 / (a + 4 / (a + 0.65))))) / 2.506628274631;
        }
        return x > 0 ? 1 - c : c;
    }
}
