package com.traderakshak.broker;

import com.traderakshak.broker.BrokerModels.BrokerException;
import com.traderakshak.broker.BrokerPreferenceService.BrokerPreferences;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The only place that decides which broker does what.
 *
 * <p>Application code asks for a ROLE ("place this order", "give me candles") and never names a
 * broker class. The registry reads the user's choice for that role, finds the adapter that
 * implements it, and - for the read-only roles only - walks the user's failover order when the
 * chosen broker fails, recording every switch.
 *
 * <p>Adapters are discovered from the Spring context: adding a broker means adding one bean.
 */
@Service
public class BrokerRegistry {

    private final Map<String, BrokerAdapter> adapters = new LinkedHashMap<>();
    private final BrokerPreferenceService preferences;
    private final FailoverLog failoverLog;

    public BrokerRegistry(List<BrokerAdapter> discovered, BrokerPreferenceService preferences,
                          FailoverLog failoverLog) {
        for (BrokerAdapter a : discovered) adapters.put(a.key().toLowerCase(Locale.ROOT), a);
        this.preferences = preferences;
        this.failoverLog = failoverLog;
    }

    @FunctionalInterface
    public interface BrokerCall<T, R> {
        R apply(T provider) throws Exception;
    }

    public Optional<BrokerAdapter> adapter(String key) {
        return Optional.ofNullable(key == null ? null : adapters.get(key.toLowerCase(Locale.ROOT)));
    }

    /** An adapter for {@code key} that implements {@code type}, if there is one. */
    public <T extends BrokerAdapter> Optional<T> provider(String key, Class<T> type) {
        return adapter(key).filter(type::isInstance).map(type::cast);
    }

    public BrokerPreferences preferences(long userId) {
        return preferences.get(userId);
    }

    /** The broker this user has chosen for a role. */
    public String brokerFor(long userId, BrokerRole role) {
        return preferences.get(userId).brokerFor(role);
    }

    /**
     * Who to try, in order: the chosen broker, then - only where the role allows failover - the
     * user's backups. Each must implement {@code type} and the role's capability; a backup that
     * cannot serve the role is skipped rather than tried and failed.
     */
    public <T extends BrokerAdapter> List<T> candidates(long userId, BrokerRole role, Class<T> type) {
        BrokerPreferences p = preferences.get(userId);
        List<String> order = new ArrayList<>();
        order.add(p.brokerFor(role));
        if (role.failoverAllowed()) {
            for (String k : p.failoverOrder()) if (!order.contains(k)) order.add(k);
        }
        List<T> out = new ArrayList<>();
        for (String k : order) {
            provider(k, type).filter(a -> a.supports(role.required())).ifPresent(out::add);
        }
        return out;
    }

    /**
     * Run {@code call} against the broker chosen for {@code role}, failing over to the backups
     * for read-only roles, and logging each switch.
     *
     * <p>For TRADING this is exactly one attempt. See {@link BrokerRole#TRADING} for why an order
     * must never be re-sent to a second broker.
     */
    public <T extends BrokerAdapter, R> R call(long userId, BrokerRole role, Class<T> type,
                                               String operation, BrokerCall<T, R> call)
            throws BrokerException {
        List<T> tryOrder = candidates(userId, role, type);
        if (tryOrder.isEmpty()) {
            String chosen = brokerFor(userId, role);
            throw new BrokerException("BROKER-UNAVAILABLE",
                "No broker can serve " + role.name().toLowerCase(Locale.ROOT).replace('_', ' ')
              + ": the selected broker '" + chosen + "' has no " + role.required()
              + " adapter in this application yet.");
        }
        Exception last = null;
        for (int i = 0; i < tryOrder.size(); i++) {
            T p = tryOrder.get(i);
            try {
                return call.apply(p);
            } catch (Exception e) {
                last = e;
                if (i + 1 < tryOrder.size()) {
                    failoverLog.record(userId, role, operation, p.key(),
                                       tryOrder.get(i + 1).key(), message(e));
                }
            }
        }
        if (last instanceof BrokerException be) throw be;
        throw new BrokerException("BROKER-FAILED",
            operation + " failed at every configured broker: " + message(last), last);
    }

    /**
     * Problems with a set of choices, in words; empty when every choice is servable. Checked on
     * save so an unusable selection is refused at the screen instead of failing at 15:15.
     */
    public List<String> validate(BrokerPreferences p) {
        List<String> errors = new ArrayList<>();
        for (BrokerRole role : BrokerRole.values()) {
            String k = p.brokerFor(role);
            Optional<BrokerAdapter> a = adapter(k);
            if (a.isEmpty()) {
                errors.add(label(role) + ": '" + k + "' has no adapter in this application yet.");
            } else if (!a.get().supports(role.required())) {
                errors.add(label(role) + ": " + a.get().displayName() + " does not provide "
                         + role.required() + ".");
            }
        }
        for (String k : p.failoverOrder()) {
            if (adapter(k).isEmpty()) errors.add("Failover: '" + k + "' has no adapter in this application yet.");
        }
        return errors;
    }

    /** Every registered adapter and which roles it can take, for the Broker screen. */
    public List<Map<String, Object>> catalogue() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (BrokerAdapter a : adapters.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", a.key());
            m.put("name", a.displayName());
            m.put("capabilities", a.capabilities().stream().map(Enum::name).sorted().toList());
            List<String> roles = new ArrayList<>();
            for (BrokerRole r : BrokerRole.values()) if (a.supports(r.required())) roles.add(r.name());
            m.put("roles", roles);
            out.add(m);
        }
        return out;
    }

    private static String label(BrokerRole role) {
        return switch (role) {
            case TRADING -> "Trading broker";
            case MARKET_DATA -> "Market data broker";
            case BACKFILL -> "Backfill broker";
        };
    }

    private static String message(Exception e) {
        if (e == null) return "unknown error";
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
