package io.github.brayandm.matching.benchmark.delivery;

import io.github.brayandm.matching.benchmark.delivery.BarcelonaMap.Point;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaMap.StreetGrid;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.IntFunction;
import java.util.stream.Stream;

final class BarcelonaRoutes {
  static final int SERVICE_TARGET_SECONDS = 45 * 60;
  static final int ORDER_LIMIT = 12;
  static final int MAX_ROUTE_ORDERS = 4;
  private static final int NEAREST_COURIERS = 6;
  private static final int COMPANIONS = 4;
  private static final int MAX_EXTRA_SECONDS = 480;
  private static final int PICKUP_HANDOFF_SECONDS = 35;
  private static final int DROPOFF_HANDOFF_SECONDS = 45;
  static final int MAX_PICKUP_WAIT_SECONDS = 10 * 60;
  private final long seed;
  private final boolean preferOnTime;
  private final StreetGrid grid;
  private final int maxPickupWaitSeconds;
  private final boolean requireOnTime;
  private final double latestHandoff;

  BarcelonaRoutes(long seed) {
    this(seed, false);
  }

  BarcelonaRoutes(long seed, boolean preferOnTime) {
    this(seed, preferOnTime, StreetGrid.REGIONAL);
  }

  BarcelonaRoutes(long seed, boolean preferOnTime, StreetGrid grid) {
    this(seed, preferOnTime, grid, MAX_PICKUP_WAIT_SECONDS, false);
  }

  BarcelonaRoutes(
      long seed,
      boolean preferOnTime,
      StreetGrid grid,
      int maxPickupWaitSeconds,
      boolean requireOnTime) {
    this(seed, preferOnTime, grid, maxPickupWaitSeconds, requireOnTime, Double.POSITIVE_INFINITY);
  }

  BarcelonaRoutes(
      long seed,
      boolean preferOnTime,
      StreetGrid grid,
      int maxPickupWaitSeconds,
      boolean requireOnTime,
      double latestHandoff) {
    this.seed = seed;
    this.preferOnTime = preferOnTime;
    this.grid = grid;
    this.maxPickupWaitSeconds = maxPickupWaitSeconds;
    this.requireOnTime = requireOnTime;
    this.latestHandoff = latestHandoff;
  }

  List<Route> candidates(
      List<Order> orders,
      List<Available> couriers,
      double now,
      int maxOrders,
      BiPredicate<Available, Order> inRange) {
    return candidates(orders, couriers, now, maxOrders, inRange, NEAREST_COURIERS);
  }

  List<Route> candidates(
      List<Order> orders,
      List<Available> couriers,
      double now,
      int maxOrders,
      BiPredicate<Available, Order> inRange,
      int singleCourierLimit) {
    if (orders.size() > ORDER_LIMIT)
      throw new IllegalArgumentException("Too many orders in a batch");
    var result = new ArrayList<Route>();
    for (var order : orders) {
      feasibleRoutes(couriers, List.of(order), now, inRange, singleCourierLimit)
          .forEach(result::add);
    }
    addCombinations(orders, couriers, now, maxOrders, inRange, false, result);
    return result;
  }

  List<Route> mixedCandidates(
      List<Order> orders,
      List<Available> couriers,
      double now,
      int maxOrders,
      BiPredicate<Available, Order> inRange) {
    var result = new ArrayList<Route>();
    addCombinations(orders, couriers, now, maxOrders, inRange, true, result);
    return result;
  }

  private void addCombinations(
      List<Order> orders,
      List<Available> couriers,
      double now,
      int maxOrders,
      BiPredicate<Available, Order> inRange,
      boolean mixedOnly,
      List<Route> result) {
    var seen = new HashSet<List<Integer>>();
    if (maxOrders > 1) {
      Comparator<Route> rank = Comparator.comparingLong(Route::cost);
      if (preferOnTime) {
        var ordersById = new HashMap<Integer, Order>();
        orders.forEach(order -> ordersById.put(order.id(), order));
        rank = Comparator.comparingLong(route -> score(route, ordersById::get));
      }

      for (var anchor : orders) {
        var companions =
            orders.stream()
                .filter(order -> order.id() != anchor.id())
                .filter(order -> distance(anchor.pickup(), order.pickup()) <= 1_500)
                .filter(order -> distance(anchor.dropOff(), order.dropOff()) <= 2_500)
                .sorted(
                    Comparator.comparingLong(
                        order ->
                            distance(anchor.pickup(), order.pickup())
                                + distance(anchor.dropOff(), order.dropOff())))
                .limit(COMPANIONS)
                .toList();
        var pairs = new ArrayList<List<Route>>();
        var triples = new ArrayList<List<Route>>();
        var quadruples = new ArrayList<List<Route>>();
        for (int first = 0; first < companions.size(); first++) {
          evaluate(
              List.of(anchor, companions.get(first)),
              couriers,
              seen,
              now,
              pairs,
              inRange,
              rank,
              mixedOnly);
          if (maxOrders >= 3) {
            for (int second = first + 1; second < companions.size(); second++) {
              evaluate(
                  List.of(anchor, companions.get(first), companions.get(second)),
                  couriers,
                  seen,
                  now,
                  triples,
                  inRange,
                  rank,
                  mixedOnly);
              if (maxOrders == MAX_ROUTE_ORDERS) {
                for (int third = second + 1; third < companions.size(); third++) {
                  evaluate(
                      List.of(
                          anchor,
                          companions.get(first),
                          companions.get(second),
                          companions.get(third)),
                      couriers,
                      seen,
                      now,
                      quadruples,
                      inRange,
                      rank,
                      mixedOnly);
                }
              }
            }
          }
        }
        retain(pairs, result, seen, 2, rank);
        retain(triples, result, seen, 1, rank);
        retain(quadruples, result, seen, 1, rank);
      }
    }
  }

  private void evaluate(
      List<Order> orders,
      List<Available> couriers,
      Set<List<Integer>> seen,
      double now,
      List<List<Route>> alternatives,
      BiPredicate<Available, Order> inRange,
      Comparator<Route> rank,
      boolean mixedOnly) {
    if (mixedOnly && orders.stream().allMatch(order -> order.cell() == orders.getFirst().cell())) {
      return;
    }
    var ids = orders.stream().map(Order::id).sorted().toList();
    if (seen.contains(ids)) return;
    var routes =
        feasibleRoutes(couriers, orders, now, inRange, NEAREST_COURIERS)
            .sorted(rank.thenComparingInt(Route::courier))
            .limit(2)
            .toList();
    if (!routes.isEmpty()) alternatives.add(routes);
  }

  private static void retain(
      List<List<Route>> alternatives,
      List<Route> result,
      Set<List<Integer>> seen,
      int limit,
      Comparator<Route> rank) {
    alternatives.stream()
        .sorted((a, b) -> rank.compare(a.getFirst(), b.getFirst()))
        .limit(limit)
        .forEach(
            group -> {
              if (seen.add(group.getFirst().orders())) result.addAll(group);
            });
  }

  private Stream<Route> feasibleRoutes(
      List<Available> couriers,
      List<Order> orders,
      double now,
      BiPredicate<Available, Order> inRange,
      int courierLimit) {
    var eligible =
        couriers.stream()
            .filter(courier -> orders.stream().allMatch(order -> inRange.test(courier, order)));
    if (preferOnTime) {
      eligible =
          eligible
              .map(courier -> new CourierEta(courier, directEta(courier, orders, now)))
              .sorted(
                  Comparator.comparingDouble(CourierEta::dropOff)
                      .thenComparingInt(eta -> eta.courier().id()))
              .map(CourierEta::courier);
    } else {
      eligible =
          eligible.sorted(
              Comparator.<Available>comparingLong(
                      courier ->
                          orders.stream()
                              .mapToLong(order -> distance(courier.point(), order.pickup()))
                              .min()
                              .orElseThrow())
                  .thenComparingInt(Available::id));
    }
    return eligible
        .map(courier -> best(courier, orders, now))
        .filter(Objects::nonNull)
        .limit(courierLimit);
  }

  private double directEta(Available courier, List<Order> orders, double now) {
    double latestDropOff = now;
    for (var order : orders) {
      latestDropOff = Math.max(latestDropOff, directHandoff(courier, order, now));
    }
    return latestDropOff;
  }

  double directHandoff(Available courier, Order order, double now) {
    var pickup = order.pickup();
    double pickupArrival =
        now
            + travelSeconds(
                distance(courier.point(), pickup),
                courier.speedKmh(),
                now,
                legKey(courier.point(), pickup));
    double pickupDeparture = Math.max(pickupArrival, order.ready()) + PICKUP_HANDOFF_SECONDS;
    return pickupDeparture
        + travelSeconds(
            distance(pickup, order.dropOff()),
            courier.speedKmh(),
            pickupDeparture,
            legKey(pickup, order.dropOff()))
        + DROPOFF_HANDOFF_SECONDS;
  }

  private record CourierEta(Available courier, double dropOff) {}

  long score(Route route, IntFunction<Order> orderById) {
    if (!preferOnTime) return route.cost();
    double cost = route.finished() - route.started();
    for (var stop : route.stops()) {
      if (stop.kind().equals("DROP_OFF")) {
        cost += lateness(orderById.apply(stop.order()), stop.departure());
      }
    }
    return Math.round(cost);
  }

  private static double lateness(Order order, double dropOff) {
    return Math.max(0, dropOff - order.appears() - SERVICE_TARGET_SECONDS);
  }

  Route best(Available courier, List<Order> orders, double now) {
    return new Search(courier, orders, now).best;
  }

  long latestPickupStart(Order order) {
    long nominalRideSeconds =
        (long) Math.ceil(distance(order.pickup(), order.dropOff()) * 3.6 / 19);
    return order.appears()
        + SERVICE_TARGET_SECONDS
        - nominalRideSeconds
        - PICKUP_HANDOFF_SECONDS
        - DROPOFF_HANDOFF_SECONDS;
  }

  long distance(Point from, Point to) {
    return from.manhattan(to, grid);
  }

  static long legKey(Point origin, Point destination) {
    return ((long) origin.hashCode() << 32) ^ Integer.toUnsignedLong(destination.hashCode());
  }

  int travelSeconds(long meters, int speedKmh, double departure, long legKey) {
    int hour = (int) (departure / 3_600) % 24;
    boolean peak =
        (hour >= 8 && hour < 10) || (hour >= 13 && hour < 15) || (hour >= 19 && hour < 22);
    long hash = seed ^ legKey ^ (hour * 0x9e3779b97f4a7c15L);
    hash = (hash ^ (hash >>> 33)) * 0xff51afd7ed558ccdL;
    hash = (hash ^ (hash >>> 33)) * 0xc4ceb9fe1a85ec53L;
    int delayBasisPoints =
        peak
            ? 1_500 + Math.floorMod(hash ^ (hash >>> 33), 2_501)
            : Math.floorMod(hash ^ (hash >>> 33), 1_001);
    return (int) Math.ceil(meters * 3.6 / speedKmh * (1 + delayBasisPoints / 10_000.0));
  }

  private final class Search {
    private final Available courier;
    private final List<Order> orders;
    private final double now;
    private final int complete;
    private final double[] latest;
    private final long[][] distances;
    private final long[][] legKeys;
    private final Stop[] path;
    private Route best;
    private double bestScore = Double.POSITIVE_INFINITY;

    Search(Available courier, List<Order> orders, double now) {
      this.courier = courier;
      this.orders = orders;
      this.now = now;
      complete = (1 << orders.size()) - 1;
      path = new Stop[orders.size() * 2];
      latest = new double[orders.size()];
      var points = new ArrayList<Point>();
      points.add(courier.point());
      for (var order : orders) {
        points.add(order.pickup());
        points.add(order.dropOff());
      }
      distances = new long[points.size()][points.size()];
      legKeys = new long[points.size()][points.size()];
      for (int from = 0; from < points.size(); from++) {
        for (int to = 0; to < points.size(); to++) {
          var origin = points.get(from);
          var destination = points.get(to);
          distances[from][to] = distance(origin, destination);
          legKeys[from][to] = legKey(origin, destination);
        }
      }
      for (int i = 0; i < orders.size(); i++) {
        int pickup = 2 * i + 1;
        double pickupDeparture =
            Math.max(now + travel(0, pickup, now), orders.get(i).ready()) + PICKUP_HANDOFF_SECONDS;
        latest[i] =
            pickupDeparture + travel(pickup, pickup + 1, pickupDeparture) + MAX_EXTRA_SECONDS;
      }
      visit(0, 0, 0, 0, now, 0, 0, 0);
    }

    private int travel(int from, int to, double departure) {
      return travelSeconds(distances[from][to], courier.speedKmh(), departure, legKeys[from][to]);
    }

    private void visit(
        int picked,
        int dropped,
        int depth,
        int from,
        double at,
        long distance,
        double pickupWait,
        double lateSeconds) {
      double score = at + lateSeconds;
      if (score >= bestScore) return;
      if (dropped == complete) {
        bestScore = score;
        best =
            new Route(
                courier.id(),
                courier.point(),
                now,
                at,
                distance,
                pickupWait,
                orders.stream().map(Order::id).sorted().toList(),
                List.of(path.clone()));
        return;
      }
      for (int i = 0; i < orders.size(); i++) {
        int bit = 1 << i;
        if ((dropped & bit) != 0) continue;
        var order = orders.get(i);
        boolean pickup = (picked & bit) == 0;
        int target = 2 * i + (pickup ? 1 : 2);
        long meters = distances[from][target];
        double arrival = at + travel(from, target, at);
        if (!pickup && arrival > latest[i]) continue;
        double wait = pickup ? Math.max(0, order.ready() - arrival) : 0;
        if (wait > maxPickupWaitSeconds) continue;
        double departure =
            pickup
                ? Math.max(arrival, order.ready()) + PICKUP_HANDOFF_SECONDS
                : arrival + DROPOFF_HANDOFF_SECONDS;
        if (departure > latestHandoff
            || (requireOnTime && !pickup && lateness(order, departure) > 0)) continue;
        path[depth] =
            new Stop(
                order.id(),
                pickup ? "PICKUP" : "DROP_OFF",
                pickup ? order.pickup() : order.dropOff(),
                arrival,
                departure,
                meters);
        visit(
            picked | bit,
            pickup ? dropped : dropped | bit,
            depth + 1,
            target,
            departure,
            distance + meters,
            pickupWait + wait,
            lateSeconds + (preferOnTime && !pickup ? lateness(order, departure) : 0));
      }
    }
  }

  record Order(
      int id,
      int appears,
      int ready,
      long cell,
      int zone,
      Point pickup,
      long dropOffCell,
      int dropOffZone,
      Point dropOff) {}

  record Available(int id, long cell, Point point, int speedKmh) {}

  record Stop(
      int order, String kind, Point point, double arrival, double departure, long legMeters) {}

  record Route(
      int courier,
      Point origin,
      double started,
      double finished,
      long meters,
      double pickupWaitSeconds,
      List<Integer> orders,
      List<Stop> stops) {
    long cost() {
      return Math.round(finished - started);
    }
  }
}
