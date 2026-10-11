package io.github.brayandm.matching.benchmark;

import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

final class RegionalScaleBenchmark {
  private static final int ROUND_MILLIS = 1_000;
  private static final int RESERVE_PER_CELL = 6;
  private static final long SEED = 0;

  private RegionalScaleBenchmark() {}

  public static void main(String[] args) throws Exception {
    String suite = args[0].toLowerCase(Locale.ROOT);
    int orders = Integer.parseInt(args[1]);
    int couriers = Integer.parseInt(args[2]);
    int replicate = args.length > 3 ? Integer.parseInt(args[3]) : 1;
    if (orders < 1 || couriers < 1 || replicate < 1) {
      throw new IllegalArgumentException("Expected positive order, courier and replicate counts");
    }
    var defaults = BarcelonaDay.Config.parse(new String[0]);
    boolean study = suite.equals("study");
    var map =
        study
            ? BarcelonaMap.regional(defaults.workers(), SEED, 3)
            : BarcelonaMap.regional(defaults.workers(), SEED);
    var trials =
        switch (suite) {
          case "pairs" -> PAIRS;
          case "mip" -> MIP;
          case "study" ->
              java.util.stream.Stream.concat(
                      java.util.stream.Stream.concat(PAIRS.stream(), MIP.stream()),
                      java.util.stream.Stream.of(new Trial(AlgorithmPolicy.CP_SAT, 1)))
                  .toList();
          default -> throw new IllegalArgumentException("Unknown suite: " + suite);
        };
    var output =
        Path.of(
            "build/reports/regional-scale", study ? "study-" + replicate + ".csv" : suite + ".csv");
    Files.createDirectories(output.getParent());
    try (var csv = Files.newBufferedWriter(output)) {
      csv.write(
          "solver,couriers,orders,workers,dispatch_s,completed,completed_by_midnight,pooled_routes,"
              + "unsolved_batches,solve_p95_ms,cells,round_ms,seed,workload_sha256,"
              + "total_courier_s,cell_mean_cost_s,order_mean_cost_s,reserve_couriers,reserve_return_s,last_delivery_s,max_orders_per_route,replicate,delivery_p50_s,delivery_p95_s,delivery_route_s,delivery_p99_s,ready_delivery_p50_s,ready_delivery_p95_s,ready_delivery_p99_s\n");
      // Rotate the study order across fresh JVMs to spread first-run effects.
      for (int index = 0; index < trials.size(); index++) {
        var trial = trials.get(study ? (index + replicate - 1) % trials.size() : index);
        var config =
            new BarcelonaDay.Config(
                orders,
                couriers,
                defaults.workers(),
                trial.maxOrders(),
                defaults.expandBeforeReadySeconds(),
                defaults.limitMs(),
                SEED,
                trial.solver(),
                defaults.output());
        var completion =
            new BarcelonaDay(config, map, RESERVE_PER_CELL).runToCompletion(ROUND_MILLIS);
        var row = summarize(completion, config, map.cells().size(), replicate);
        csv.write(row);
        csv.flush();
        System.out.print(row);
      }
    }
  }

  private static String summarize(
      BarcelonaDay.Completion completion, BarcelonaDay.Config config, int cells, int replicate)
      throws Exception {
    var day = completion.recording();
    long routeTime = day.routes().stream().mapToLong(BarcelonaRoutes.Route::cost).sum();
    long totalCost = routeTime + completion.reserveReturnSeconds();
    var metrics = deliveryMetrics(day.orders(), day.routes(), completion.completedOrders());
    long pooled = day.routes().stream().filter(route -> route.orders().size() > 1).count();
    long unsolved =
        day.dispatches().stream().filter(batch -> batch.status().equals("NOT_SOLVED")).count();
    var solveMillis =
        day.dispatches().stream()
            .filter(batch -> batch.candidates() > 0)
            .mapToDouble(BarcelonaDay.Dispatch::solveMs)
            .sorted()
            .toArray();
    double p95 =
        solveMillis.length == 0 ? 0 : solveMillis[(int) Math.ceil(solveMillis.length * .95) - 1];
    return String.format(
        Locale.ROOT,
        "%s,%d,%d,%d,%.3f,%d,%d,%d,%d,%.2f,%d,%d,%d,%s,%d,%.6f,%.6f,%d,%d,%.3f,%d,%d,%.3f,%.3f,%d,%.3f,%.3f,%.3f,%.3f%n",
        day.solver(),
        config.couriers(),
        config.orders(),
        config.workers(),
        day.wallSeconds(),
        completion.completedOrders(),
        metrics.completedByMidnight(),
        pooled,
        unsolved,
        p95,
        cells,
        ROUND_MILLIS,
        config.seed(),
        fingerprint(day),
        totalCost,
        (double) totalCost / cells,
        (double) totalCost / completion.completedOrders(),
        day.couriers().size() - config.couriers(),
        completion.reserveReturnSeconds(),
        day.routes().stream().mapToDouble(BarcelonaRoutes.Route::finished).max().orElseThrow(),
        config.maxOrders(),
        replicate,
        metrics.sinceArrival().p50(),
        metrics.sinceArrival().p95(),
        routeTime,
        metrics.sinceArrival().p99(),
        metrics.sinceReady().p50(),
        metrics.sinceReady().p95(),
        metrics.sinceReady().p99());
  }

  static DeliveryMetrics deliveryMetrics(
      List<BarcelonaRoutes.Order> orders, List<BarcelonaRoutes.Route> routes, int completed) {
    var sinceArrival = new double[completed];
    var sinceReady = new double[completed];
    var delivered = new boolean[orders.size()];
    int index = 0;
    int byMidnight = 0;
    int withinTarget = 0;
    for (var route : routes) {
      for (var stop : route.stops()) {
        if (!stop.kind().equals("DROP_OFF")) continue;
        var order = orders.get(stop.order());
        double readyToDelivery = stop.departure() - order.ready();
        if (index >= completed || delivered[stop.order()] || readyToDelivery < 0) {
          throw new IllegalStateException("Invalid drop-off for order " + stop.order());
        }
        delivered[stop.order()] = true;
        double elapsed = stop.departure() - order.appears();
        sinceArrival[index] = elapsed;
        if (elapsed <= BarcelonaRoutes.SERVICE_TARGET_SECONDS) withinTarget++;
        sinceReady[index++] = readyToDelivery;
        if (stop.departure() <= BarcelonaDay.DAY) byMidnight++;
      }
    }
    if (index != completed || completed == 0) {
      throw new IllegalStateException("Expected one drop-off for every completed order");
    }
    return new DeliveryMetrics(
        percentiles(sinceArrival), percentiles(sinceReady), byMidnight, withinTarget);
  }

  private static Percentiles percentiles(double[] values) {
    Arrays.sort(values);
    return new Percentiles(
        percentile(values, .50), percentile(values, .95), percentile(values, .99));
  }

  record DeliveryMetrics(
      Percentiles sinceArrival,
      Percentiles sinceReady,
      int completedByMidnight,
      int withinTarget) {}

  record Percentiles(double p50, double p95, double p99) {}

  private static String fingerprint(BarcelonaDay.Recording day) throws Exception {
    var digest = MessageDigest.getInstance("SHA-256");
    for (var courier : day.couriers()) {
      digest.update(courier.toString().getBytes(StandardCharsets.UTF_8));
    }
    for (var order : day.orders()) {
      digest.update(order.toString().getBytes(StandardCharsets.UTF_8));
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  private static double percentile(double[] values, double fraction) {
    return values[(int) Math.ceil(values.length * fraction) - 1];
  }

  private record Trial(AlgorithmPolicy solver, int maxOrders) {}

  private static final List<Trial> PAIRS =
      List.of(
          new Trial(AlgorithmPolicy.HOPCROFT_KARP, 1),
          new Trial(AlgorithmPolicy.HUNGARIAN, 1),
          new Trial(AlgorithmPolicy.MIN_COST_MAX_FLOW, 1));
  private static final List<Trial> MIP =
      List.of(
          new Trial(AlgorithmPolicy.SCIP, 3),
          new Trial(AlgorithmPolicy.CP_SAT, 3),
          new Trial(AlgorithmPolicy.HIGHS, 3));
}
