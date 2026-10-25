package io.github.brayandm.matching.benchmark;

import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;

final class RegionalServiceBenchmark {
  private RegionalServiceBenchmark() {}

  public static void main(String[] args) throws Exception {
    if (args.length < 3 || args.length > 4) {
      throw new IllegalArgumentException(
          "Expected courier count, solver, policy and optional synergy");
    }
    int couriers = Integer.parseInt(args[0]);
    if (couriers < 1) throw new IllegalArgumentException("Expected a positive courier count");
    var solver = AlgorithmPolicy.valueOf(args[1]);
    int maxOrders =
        switch (solver) {
          case MIN_COST_MAX_FLOW, HUNGARIAN -> 1;
          case SCIP, CP_SAT, HIGHS -> 3;
          default -> throw new IllegalArgumentException("Expected a solver that minimizes cost");
        };
    String policy = args[2];
    boolean preferOnTime =
        switch (policy) {
          case "baseline" -> false;
          case "eta" -> true;
          default -> throw new IllegalArgumentException("Expected baseline or eta");
        };
    String synergy = args.length == 4 ? args[3] : "measured";
    var config =
        BarcelonaDay.Config.parse(
            new String[] {
              "--orders=120000",
              "--couriers=" + couriers,
              "--max-orders=" + maxOrders,
              "--solver=" + solver,
              "--seed=0",
              "--synergy=" + synergy
            });
    var map = BarcelonaMap.regional(config.workers(), config.seed());
    var completion = new BarcelonaDay(config, map, 6, preferOnTime).runToCompletion(1_000);
    var day = completion.recording();
    var metrics =
        RegionalScaleBenchmark.deliveryMetrics(
            day.orders(), day.routes(), completion.completedOrders());
    long cost =
        day.routes().stream().mapToLong(BarcelonaRoutes.Route::cost).sum()
            + completion.reserveReturnSeconds();
    var digest = MessageDigest.getInstance("SHA-256");
    for (var order : day.orders()) digest.update(order.toString().getBytes(StandardCharsets.UTF_8));
    var ordersHash = HexFormat.of().formatHex(digest.digest());
    for (var courier : day.couriers())
      digest.update(courier.toString().getBytes(StandardCharsets.UTF_8));
    var fleetHash = HexFormat.of().formatHex(digest.digest());
    long scheduledSeconds =
        day.couriers().stream()
            .limit(couriers)
            .mapToLong(courier -> courier.end() - courier.start())
            .sum();
    var placed = metrics.sinceArrival();
    var ready = metrics.sinceReady();
    var header =
        "couriers,solver,policy,orders,completed,within_45,after_midnight,"
            + "placed_p50_s,placed_p95_s,placed_p99_s,ready_p50_s,ready_p95_s,ready_p99_s,"
            + "courier_s,scheduled_s,cells,orders_sha256,fleet_sha256";
    var row =
        String.format(
            Locale.ROOT,
            "%d,%s,%s,%d,%d,%d,%d,%.0f,%.0f,%.0f,%.0f,%.0f,%.0f,%d,%d,%d,%s,%s",
            couriers,
            solver,
            policy,
            config.orders(),
            completion.completedOrders(),
            metrics.withinTarget(),
            completion.completedOrders() - metrics.completedByMidnight(),
            placed.p50(),
            placed.p95(),
            placed.p99(),
            ready.p50(),
            ready.p95(),
            ready.p99(),
            cost,
            scheduledSeconds,
            map.cells().size(),
            ordersHash,
            fleetHash);
    String suffix = "-off";
    if (config.grouping() != null) {
      synergy = config.grouping().synergy().name().toLowerCase(Locale.ROOT);
      suffix =
          config.grouping().synergy() == BarcelonaGrouping.Synergy.MEASURED ? "" : "-" + synergy;
      long conflicts = day.dispatches().stream().mapToLong(BarcelonaDay.Dispatch::conflicts).sum();
      header += ",synergy,conflicts";
      row += "," + synergy + "," + conflicts;
    }
    var output =
        Path.of(
            "build/reports/regional-scale",
            "service-%d-%s-%s%s.csv".formatted(couriers, solver, policy, suffix));
    Files.createDirectories(output.getParent());
    Files.writeString(output, header + "\n" + row + "\n");
    System.out.println(row);
  }
}
