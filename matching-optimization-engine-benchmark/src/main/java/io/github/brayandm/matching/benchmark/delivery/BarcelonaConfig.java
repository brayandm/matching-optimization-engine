package io.github.brayandm.matching.benchmark.delivery;

import static io.github.brayandm.matching.benchmark.delivery.BarcelonaDay.DEFAULT_WORKERS;

import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

record BarcelonaConfig(
    int orders,
    int couriers,
    int workers,
    int maxOrders,
    int expandBeforeReadySeconds,
    int limitMs,
    long seed,
    AlgorithmPolicy solver,
    Path output,
    int pickupWaitSeconds,
    boolean requireOnTime,
    int roundMs,
    boolean onTimeCost,
    boolean outerRingWhenReady,
    boolean latestPickupPriority,
    boolean crossZoneOrders,
    boolean peakStaffing,
    boolean jointDispatch,
    BarcelonaGrouping.Options grouping) {
  private static final int DEFAULT_EXPAND_BEFORE_READY_SECONDS = 300;
  private static final int DEFAULT_LIMIT_MS = 100;
  private static final long DEFAULT_SEED = 0;

  BarcelonaConfig(
      int orders, int couriers, int workers, int maxOrders, AlgorithmPolicy solver, Path output) {
    this(
        orders,
        couriers,
        workers,
        maxOrders,
        DEFAULT_EXPAND_BEFORE_READY_SECONDS,
        DEFAULT_LIMIT_MS,
        DEFAULT_SEED,
        solver,
        output,
        BarcelonaRoutes.MAX_PICKUP_WAIT_SECONDS,
        false,
        0,
        false,
        false,
        false,
        false,
        false,
        false,
        null);
  }

  static BarcelonaConfig parseExample(String[] args) {
    var options = new ArrayList<>(List.of(args));
    Map.of(
            "solver", "CP_SAT",
            "couriers", "800",
            "pickup-wait-seconds", "300",
            "on-time-cost", "true")
        .forEach(
            (key, value) -> {
              String prefix = "--" + key + "=";
              if (options.stream().noneMatch(option -> option.startsWith(prefix))) {
                options.add(prefix + value);
              }
            });
    return parse(options.toArray(String[]::new));
  }

  static BarcelonaConfig parse(String[] args) {
    var settings = new LinkedHashMap<String, String>();
    for (var arg : args) {
      var parts = arg.split("=", 2);
      if (parts.length != 2
          || !parts[0].startsWith("--")
          || settings.putIfAbsent(parts[0].substring(2), parts[1]) != null) {
        throw new IllegalArgumentException("Expected unique --option=value: " + arg);
      }
    }
    int orders = positive(settings, "orders", 12_000);
    int couriers = positive(settings, "couriers", 500);
    int workers = positive(settings, "workers", DEFAULT_WORKERS);
    if (workers > BarcelonaMap.MAX_WORKERS) {
      throw new IllegalArgumentException(
          "--workers must be between 1 and " + BarcelonaMap.MAX_WORKERS);
    }
    var solver = AlgorithmPolicy.valueOf(take(settings, "solver", "SCIP").toUpperCase(Locale.ROOT));
    boolean supportsPooledRoutes =
        solver.bundledCapabilities().contains(Capability.ASSIGNMENT_CANDIDATE_NODE_GROUPS);
    int max = positive(settings, "max-orders", supportsPooledRoutes ? 3 : 1);
    int expandBeforeReady =
        positive(settings, "expand-before-ready-seconds", DEFAULT_EXPAND_BEFORE_READY_SECONDS);
    int pickupWait =
        nonnegative(settings, "pickup-wait-seconds", BarcelonaRoutes.MAX_PICKUP_WAIT_SECONDS);
    int roundMs = nonnegative(settings, "round-ms", 0);
    boolean requireOnTime = flag(settings, "require-on-time");
    boolean onTimeCost = flag(settings, "on-time-cost");
    boolean outerRingWhenReady = flag(settings, "outer-ring-when-ready");
    boolean latestPickupPriority = flag(settings, "latest-pickup-priority");
    boolean crossZoneOrders = flag(settings, "cross-zone-orders");
    boolean peakStaffing = flag(settings, "peak-staffing");
    boolean jointDispatch = flag(settings, "joint-dispatch");
    if (jointDispatch && roundMs == 0) {
      throw new IllegalArgumentException("--joint-dispatch requires a positive --round-ms");
    }
    String synergy = take(settings, "synergy", jointDispatch ? "off" : "measured");
    BarcelonaGrouping.Options grouping = null;
    if (!synergy.equals("off")) {
      if (jointDispatch)
        throw new IllegalArgumentException("Choose either --synergy or --joint-dispatch");
      grouping =
          new BarcelonaGrouping.Options(
              BarcelonaGrouping.Synergy.valueOf(synergy.replace('-', '_').toUpperCase(Locale.ROOT)),
              positive(settings, "group-orders", 24),
              positive(settings, "group-routes", 240));
    }
    int limit = positive(settings, "limit-ms", DEFAULT_LIMIT_MS);
    long seed = Long.parseLong(take(settings, "seed", Long.toString(DEFAULT_SEED)));
    var output = Path.of(take(settings, "output", "build/reports/replay/barcelona.json"));
    if (!output.toString().endsWith(".json") && !output.toString().endsWith(".json.gz")) {
      throw new IllegalArgumentException("--output must end in .json or .json.gz");
    }
    if (!settings.isEmpty())
      throw new IllegalArgumentException("Unknown options: " + settings.keySet());
    if (max > BarcelonaRoutes.MAX_ROUTE_ORDERS) {
      throw new IllegalArgumentException(
          "Routes can carry up to " + BarcelonaRoutes.MAX_ROUTE_ORDERS + " orders");
    }
    if (max > 1 && !supportsPooledRoutes) {
      throw new IllegalArgumentException("Pooled routes require SCIP, CP_SAT, or HIGHS");
    }
    return new BarcelonaConfig(
        orders,
        couriers,
        workers,
        max,
        expandBeforeReady,
        limit,
        seed,
        solver,
        output,
        pickupWait,
        requireOnTime,
        roundMs,
        onTimeCost,
        outerRingWhenReady,
        latestPickupPriority,
        crossZoneOrders,
        peakStaffing,
        jointDispatch,
        grouping);
  }

  private static boolean flag(Map<String, String> settings, String key) {
    return switch (take(settings, key, "false")) {
      case "true" -> true;
      case "false" -> false;
      default -> throw new IllegalArgumentException("--" + key + " must be true or false");
    };
  }

  private static String take(Map<String, String> settings, String key, String fallback) {
    var value = settings.remove(key);
    return value == null ? fallback : value;
  }

  private static int positive(Map<String, String> settings, String key, int fallback) {
    int value = Integer.parseInt(take(settings, key, Integer.toString(fallback)));
    if (value < 1) throw new IllegalArgumentException(key + " must be positive");
    return value;
  }

  private static int nonnegative(Map<String, String> settings, String key, int fallback) {
    int value = Integer.parseInt(take(settings, key, Integer.toString(fallback)));
    if (value < 0) throw new IllegalArgumentException(key + " cannot be negative");
    return value;
  }
}
