package com.signoff.sut.admin;

import com.signoff.sut.api.ApiException;
import com.signoff.sut.api.Views;
import com.signoff.sut.config.BugToggles;
import com.signoff.sut.config.FaultInjector;
import com.signoff.sut.config.FaultInjector.Fault;
import com.signoff.sut.domain.OrderToCashService;
import com.signoff.sut.domain.ReferenceData;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Test-harness controls. Not part of the "real" API: lets SignOff switch bugs
 * and faults between runs and read state for database-style assertions.
 */
@RestController
public class AdminController {

    private final BugToggles bugs;
    private final FaultInjector faults;
    private final ReferenceData referenceData;
    private final OrderToCashService service;
    private final Views views;

    public AdminController(BugToggles bugs, FaultInjector faults, ReferenceData referenceData,
                           OrderToCashService service, Views views) {
        this.bugs = bugs;
        this.faults = faults;
        this.referenceData = referenceData;
        this.service = service;
        this.views = views;
    }

    public record BugsRequest(List<String> bugs) {
    }

    public record FaultsRequest(Map<String, Double> faults) {
    }

    @GetMapping("/__admin/config")
    public Map<String, Object> config() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("bugs", bugs.enabled());
        m.put("faults", faults.current());
        m.put("discountCodesLoaded", referenceData.discountCodesLoaded());
        return m;
    }

    @PostMapping("/__admin/bugs")
    public Map<String, Object> setBugs(@RequestBody BugsRequest req) {
        bugs.set(req.bugs() == null ? List.of() : req.bugs());
        return config();
    }

    @PostMapping("/__admin/faults")
    public Map<String, Object> setFaults(@RequestBody FaultsRequest req) {
        Map<Fault, Double> parsed = new EnumMap<>(Fault.class);
        if (req.faults() != null) {
            req.faults().forEach((k, v) -> parsed.put(Fault.valueOf(k.trim().toUpperCase()), v));
        }
        faults.set(parsed);
        // Reference data is "loaded at startup", so a new fault configuration means a fresh load.
        referenceData.reseed();
        return config();
    }

    /** Clears all business data, as if the environment had been refreshed. */
    @PostMapping("/__admin/reset")
    public Map<String, Object> reset() {
        service.reset();
        referenceData.reseed();
        return config();
    }

    /**
     * Read-only view of stored records for state assertions, for example
     * GET /__admin/state/orders?customerId=1001 returns {"count": 1, "items": [...]}.
     * Filters are exact matches on top-level fields.
     */
    @GetMapping("/__admin/state/{entity}")
    public Map<String, Object> state(@PathVariable String entity, @RequestParam Map<String, String> filters) {
        List<Map<String, Object>> rows = switch (entity) {
            case "customers" -> service.allCustomers().stream().map(views::customer).toList();
            case "orders" -> service.allOrders().stream().map(views::order).toList();
            case "invoices" -> service.allInvoices().stream().map(views::invoice).toList();
            case "refunds" -> service.allRefunds().stream()
                    .map(r -> views.refund(r, service.invoiceById(r.invoiceId()))).toList();
            default -> throw ApiException.badRequest("UNKNOWN_ENTITY", "Unknown entity " + entity);
        };
        List<Map<String, Object>> matching = rows.stream()
                .filter(row -> filters.entrySet().stream()
                        .allMatch(f -> Objects.equals(String.valueOf(row.get(f.getKey())), f.getValue())))
                .toList();
        return Map.of("count", matching.size(), "items", matching);
    }
}
