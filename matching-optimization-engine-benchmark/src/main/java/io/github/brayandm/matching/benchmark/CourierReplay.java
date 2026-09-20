package io.github.brayandm.matching.benchmark;

import com.google.gson.Gson;
import com.uber.h3core.H3Core;
import io.github.brayandm.matching.benchmark.CourierTrial.Sample;
import io.github.brayandm.matching.benchmark.CourierWorkload.City;
import io.github.brayandm.matching.benchmark.CourierWorkload.Courier;
import io.github.brayandm.matching.benchmark.CourierWorkload.Delivery;
import io.github.brayandm.matching.benchmark.CourierWorkload.Pair;
import io.github.brayandm.matching.benchmark.CourierWorkload.Position;
import io.github.brayandm.matching.benchmark.CourierWorkload.Zone;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Capability;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

final class CourierReplay {
  private CourierReplay() {}

  public static void main(String[] args) throws Exception {
    var options = new HashMap<String, String>();
    for (var arg : args) {
      var pair = arg.split("=", 2);
      if (pair.length != 2
          || !pair[0].startsWith("--")
          || pair[1].isBlank()
          || options.putIfAbsent(pair[0].substring(2), pair[1]) != null) {
        throw new IllegalArgumentException("Expected unique --option=value, got " + arg);
      }
    }
    int population = positive(options, "population", "3000");
    int workers = positive(options, "workers", "4");
    int requests = positive(options, "requests", "100");
    int capacity = positive(options, "capacity", "3");
    int radius = positive(options, "radius", "7");
    int interval = positive(options, "interval-ms", "360");
    long seed = Long.parseLong(take(options, "seed", "4271"));
    var algorithm =
        AlgorithmPolicy.valueOf(
            take(options, "solver", "MIN_COST_MAX_FLOW").toUpperCase(Locale.ROOT));
    var cities =
        Arrays.stream(
                take(options, "cities", "MADRID,BARCELONA,VALENCIA,SEVILLA,ZARAGOZA,BILBAO")
                    .split(",", -1))
            .map(name -> City.valueOf(name.toUpperCase(Locale.ROOT)))
            .distinct()
            .toList();
    Path output =
        Path.of(take(options, "output", "build/reports/replay/replay.json")).toAbsolutePath();
    if (!options.isEmpty())
      throw new IllegalArgumentException("Unknown options: " + options.keySet());
    if (workers > requests) throw new IllegalArgumentException("Workers cannot exceed requests");
    if (capacity > 1 && !algorithm.bundledCapabilities().contains(Capability.NODE_CAPACITY)) {
      throw new IllegalArgumentException("The selected solver requires unit courier capacity");
    }
    var workload = new CourierWorkload(H3Core.newInstance(), cities, radius);
    var zones = workload.requests(requests, seed ^ 0xab90, 50);
    var trace = new Trace(workload.cellShapes(), workers, requests, interval);
    var trial =
        CourierTrial.run(
            workload,
            zones,
            population,
            capacity,
            workers,
            seed,
            algorithm,
            Duration.ofMillis(750),
            trace);
    var recording = trace.finish(algorithm, capacity, seed);
    Files.createDirectories(output.getParent());
    try (var writer = Files.newBufferedWriter(output)) {
      new Gson().toJson(recording, writer);
    }
    System.out.printf(
        Locale.ROOT,
        "%s · %d requests · %,d accepted claims%n",
        output,
        requests,
        trial.sum(Sample::claimedCount));
  }

  private static String take(Map<String, String> options, String key, String fallback) {
    var value = options.remove(key);
    return value == null ? fallback : value;
  }

  private static int positive(Map<String, String> options, String key, String fallback) {
    int value = Integer.parseInt(take(options, key, fallback));
    if (value < 1) throw new IllegalArgumentException(key + " must be positive");
    return value;
  }

  static final class Trace {
    private static final long MODEL_SECONDS_PER_DISPATCH_SECOND = 60;
    private final List<CellShape> shapes;
    private final Map<String, String> cityByCell;
    private final List<Courier> couriers = new ArrayList<>();
    private final List<Delivery> deliveries = new ArrayList<>();
    private final RequestTrace[] requests;
    private final int workers;
    private final long intervalNanos;
    private long started;

    Trace(List<CellShape> shapes, int workers, int requestCount, int intervalMs) {
      this.shapes = shapes;
      this.workers = workers;
      requests = new RequestTrace[requestCount];
      intervalNanos = TimeUnit.MILLISECONDS.toNanos(intervalMs);
      cityByCell = shapes.stream().collect(Collectors.toMap(CellShape::id, CellShape::city));
    }

    void addNodes(Courier courier, Delivery delivery) {
      couriers.add(courier);
      deliveries.add(delivery);
    }

    void start(long startNanos) {
      started = startNanos;
    }

    RequestTrace begin(int index, int worker, Zone zone) throws InterruptedException {
      long planned = started + index / workers * intervalNanos;
      long remaining = planned - System.nanoTime();
      if (remaining > 0) Thread.sleep(Duration.ofNanos(remaining));
      var request = new RequestTrace(this, index, worker, zone, modelSeconds(System.nanoTime()));
      requests[index] = request;
      return request;
    }

    private double modelSeconds(long now) {
      return Math.round((now - started) * (MODEL_SECONDS_PER_DISPATCH_SECOND / 1_000_000.0))
          / 1000.0;
    }

    Recording finish(AlgorithmPolicy algorithm, int capacity, long seed) {
      var recorded = Arrays.stream(requests).map(RequestTrace::record).toList();
      double dispatchEnd = recorded.stream().mapToDouble(Request::end).max().orElseThrow();
      double deliveryEnd =
          recorded.stream()
              .flatMap(request -> request.claims().stream())
              .filter(Claim::accepted)
              .mapToDouble(claim -> claim.at() + claim.eta())
              .max()
              .orElse(0);
      var positions =
          couriers.stream()
              .map(
                  courier ->
                      new CourierPoint(
                          courier.city().name(),
                          courier.vehicle().name(),
                          point(courier.position())))
              .toList();
      var orders =
          deliveries.stream()
              .map(
                  delivery ->
                      new OrderPoint(
                          delivery.city().name(),
                          point(delivery.pickup()),
                          point(delivery.dropOff()),
                          delivery.readyInSeconds()))
              .toList();
      return new Recording(
          1,
          algorithm.name(),
          capacity,
          workers,
          Long.toString(seed),
          CourierWorkload.RESOLUTION,
          dispatchEnd,
          Math.max(dispatchEnd, deliveryEnd),
          shapes,
          positions,
          orders,
          recorded);
    }
  }

  static final class RequestTrace {
    private final Trace trace;
    private final int id;
    private final int worker;
    private final String cell;
    private final List<String> ring;
    private final double start;
    private final List<Claim> claims = new ArrayList<>();
    private double lookup;
    private double captured;
    private double built;
    private double solved;
    private double end;
    private double runtimeMs;
    private int courierCount;
    private int orderCount;
    private int edges;
    private String status;

    RequestTrace(Trace trace, int id, int worker, Zone zone, double start) {
      this.trace = trace;
      this.id = id;
      this.worker = worker;
      this.start = start;
      cell = Long.toHexString(zone.orders().iterator().next());
      ring = zone.couriers().stream().map(Long::toHexString).sorted().toList();
    }

    void lookup(int couriers, int orders, long now) {
      courierCount = couriers;
      orderCount = orders;
      lookup = trace.modelSeconds(now);
    }

    void captured(long now) {
      captured = trace.modelSeconds(now);
    }

    void built(long now) {
      built = trace.modelSeconds(now);
    }

    void solved(long now) {
      solved = trace.modelSeconds(now);
    }

    void claim(Pair pair, long eta, boolean accepted) {
      double at = trace.modelSeconds(System.nanoTime());
      var courier = trace.couriers.get(pair.courier());
      var delivery = trace.deliveries.get(pair.order());
      var departure = courier.pickupDepartureSeconds(delivery);
      claims.add(
          new Claim(
              pair.courier(),
              pair.order(),
              at,
              eta,
              accepted,
              courier.approachSeconds(delivery),
              departure,
              departure + courier.dropOffTravelSeconds(delivery)));
    }

    void complete(Sample sample) {
      end = trace.modelSeconds(System.nanoTime());
      status = sample.status() == null ? "EMPTY" : sample.status().name();
      edges = sample.edges();
      runtimeMs = sample.solve() / 1_000_000.0;
    }

    private Request record() {
      return new Request(
          id,
          worker,
          trace.cityByCell.get(cell),
          cell,
          ring,
          start,
          lookup,
          captured,
          built,
          solved,
          end,
          runtimeMs,
          courierCount,
          orderCount,
          edges,
          status,
          claims);
    }
  }

  private static double[] point(Position position) {
    return new double[] {position.lat(), position.lng()};
  }

  record CellShape(String id, String city, List<double[]> boundary) {}

  private record CourierPoint(String city, String vehicle, double[] position) {}

  private record OrderPoint(String city, double[] pickup, double[] dropOff, int readyIn) {}

  record Claim(
      int courier,
      int order,
      double at,
      long eta,
      boolean accepted,
      double approach,
      double departure,
      double arrival) {}

  record Request(
      int id,
      int worker,
      String city,
      String cell,
      List<String> ring,
      double start,
      double lookup,
      double captured,
      double built,
      double solved,
      double end,
      double runtimeMs,
      int courierCount,
      int orderCount,
      int edges,
      String status,
      List<Claim> claims) {}

  record Recording(
      int version,
      String algorithm,
      int capacity,
      int workers,
      String seed,
      int resolution,
      double dispatchEnd,
      double duration,
      List<CellShape> cells,
      List<CourierPoint> couriers,
      List<OrderPoint> orders,
      List<Request> requests) {}
}
