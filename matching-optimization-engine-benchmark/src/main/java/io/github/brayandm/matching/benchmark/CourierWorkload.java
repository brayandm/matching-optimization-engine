package io.github.brayandm.matching.benchmark;

import com.uber.h3core.H3Core;
import com.uber.h3core.util.LatLng;
import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.options.NodeOptions;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.stream.IntStream;

final class CourierWorkload {
  static final int RESOLUTION = 9;
  private static final double METERS_PER_LATITUDE_DEGREE = 111_320;
  private static final int PICKUP_SERVICE_SECONDS = 40;
  private static final int DROP_OFF_SERVICE_SECONDS = 75;
  private final H3Core h3;
  private final List<Region> regions;
  private final List<Region> weightedRegions;

  CourierWorkload(H3Core h3, List<City> cities, int maxRadius) {
    this.h3 = h3;
    regions = cities.stream().map(city -> region(city, Math.min(city.radius, maxRadius))).toList();
    weightedRegions = new ArrayList<>();
    for (var region : regions) {
      for (int i = 0; i < region.city().weight; i++) weightedRegions.add(region);
    }
  }

  private Region region(City city, int radius) {
    long center = h3.latLngToCell(city.lat, city.lng, RESOLUTION);
    var cells = new HashMap<Long, Cell>();
    var cityRandom = new SplittableRandom(center);
    for (long id : h3.gridDisk(center, radius).stream().sorted().toList()) {
      var coordinates = h3.cellToLatLng(id);
      var boundary = h3.cellToBoundary(id);
      if (!boundary.stream().allMatch(city::withinCoverage)) continue;
      var merchants =
          List.of(
              samplePosition(id, coordinates, boundary, cityRandom),
              samplePosition(id, coordinates, boundary, cityRandom));
      cells.put(id, new Cell(id, coordinates, boundary, merchants));
    }
    var ordered = cells.values().stream().sorted((a, b) -> Long.compare(a.id(), b.id())).toList();
    var hotspots =
        h3.gridDisk(center, Math.min(2, radius)).stream()
            .filter(cells::containsKey)
            .sorted()
            .map(cells::get)
            .toList();
    return new Region(city, Map.copyOf(cells), ordered, hotspots);
  }

  int cellCount() {
    return regions.stream().mapToInt(region -> region.cells().size()).sum();
  }

  List<CourierReplay.CellShape> cellShapes() {
    return regions.stream()
        .flatMap(
            region ->
                region.cells().stream()
                    .map(
                        cell ->
                            new CourierReplay.CellShape(
                                Long.toHexString(cell.id()),
                                region.city().name(),
                                cell.boundary().stream()
                                    .map(point -> new double[] {point.lat, point.lng})
                                    .toList())))
        .toList();
  }

  Map<City, Integer> cellCounts() {
    var counts = new EnumMap<City, Integer>(City.class);
    regions.forEach(region -> counts.put(region.city(), region.cells().size()));
    return counts;
  }

  MatchingEngine<Integer, Courier, Integer, Delivery, Pair> load(
      int population, int courierCapacity, long seed, CourierReplay.Trace trace) {
    var engine = new MatchingEngine<Integer, Courier, Integer, Delivery, Pair>(v -> v, v -> v);
    engine.createLeftHashIndex("cell", courier -> courier.position().cell());
    engine.createRightHashIndex("cell", delivery -> delivery.pickup().cell());
    var random = new SplittableRandom(seed);
    var courierOptions = new NodeOptions().setCapacity(courierCapacity);
    var orderOptions = new NodeOptions();
    for (int id = 0; id < population; id++) {
      var courier = courier(random);
      var delivery = delivery(random);
      engine.addLeftNode(id, courier, courierOptions);
      engine.addRightNode(id, delivery, orderOptions);
      if (trace != null) trace.addNodes(courier, delivery);
    }
    return engine;
  }

  void writeSample(Path output, int size, long seed) throws IOException {
    var random = new SplittableRandom(seed);
    try (var couriers = Files.newBufferedWriter(output.resolve("sample-couriers.csv"));
        var deliveries = Files.newBufferedWriter(output.resolve("sample-deliveries.csv"))) {
      couriers.write("courier_id,city,vehicle,latitude,longitude,h3_cell\n");
      deliveries.write(
          "order_id,city,pickup_latitude,pickup_longitude,pickup_h3_cell,"
              + "drop_off_latitude,drop_off_longitude,drop_off_h3_cell,ready_in_s\n");
      for (int id = 0; id < size; id++) {
        var courier = courier(random);
        var delivery = delivery(random);
        couriers.write(
            String.format(
                Locale.ROOT,
                "%d,%s,%s,%.7f,%.7f,%x%n",
                id,
                courier.city().name(),
                courier.vehicle(),
                courier.position().lat(),
                courier.position().lng(),
                courier.position().cell()));
        deliveries.write(
            String.format(
                Locale.ROOT,
                "%d,%s,%.7f,%.7f,%x,%.7f,%.7f,%x,%d%n",
                id,
                delivery.city().name(),
                delivery.pickup().lat(),
                delivery.pickup().lng(),
                delivery.pickup().cell(),
                delivery.dropOff().lat(),
                delivery.dropOff().lng(),
                delivery.dropOff().cell(),
                delivery.readyInSeconds()));
      }
    }
  }

  List<Zone> requests(int count, long seed, int hotspotPercent) {
    var random = new SplittableRandom(seed);
    return IntStream.range(0, count)
        .mapToObj(
            ignored -> {
              var region = region(random);
              var available =
                  random.nextInt(100) < hotspotPercent ? region.hotspots() : region.cells();
              long cell = available.get(random.nextInt(available.size())).id();
              var neighbors =
                  h3.gridDisk(cell, 1).stream().filter(region.byId()::containsKey).toList();
              return new Zone(Set.of(cell), Set.copyOf(neighbors));
            })
        .toList();
  }

  private Region region(SplittableRandom random) {
    return weightedRegions.get(random.nextInt(weightedRegions.size()));
  }

  Courier courier(SplittableRandom random) {
    var region = region(random);
    var cell = region.cells().get(random.nextInt(region.cells().size()));
    var position = samplePosition(cell.id(), cell.center(), cell.boundary(), random);
    int choice = random.nextInt(100);
    var vehicle = choice < 35 ? Vehicle.BIKE : choice < 75 ? Vehicle.E_BIKE : Vehicle.SCOOTER;
    return new Courier(region.city(), position, vehicle);
  }

  Delivery delivery(SplittableRandom random) {
    var region = region(random);
    var demand = random.nextInt(100) < 4 ? region.hotspots() : region.cells();
    var cell = demand.get(random.nextInt(demand.size()));
    var pickup = cell.merchants().get(random.nextInt(cell.merchants().size()));
    var dropOff = dropOff(region, pickup, random);
    int readyIn = random.nextBoolean() ? 0 : random.nextInt(30, 241);
    return new Delivery(region.city(), pickup, dropOff, readyIn);
  }

  private Position samplePosition(
      long id, LatLng center, List<LatLng> boundary, SplittableRandom random) {
    int vertex = random.nextInt(boundary.size());
    var a = boundary.get(vertex);
    var b = boundary.get((vertex + 1) % boundary.size());
    double radius = Math.sqrt(random.nextDouble()) * 0.95;
    double mix = random.nextDouble();
    double lat = (1 - radius) * center.lat + radius * (mix * a.lat + (1 - mix) * b.lat);
    double lng = (1 - radius) * center.lng + radius * (mix * a.lng + (1 - mix) * b.lng);
    return h3.latLngToCell(lat, lng, RESOLUTION) == id
        ? new Position(id, lat, lng)
        : new Position(id, center.lat, center.lng);
  }

  private Position dropOff(Region region, Position pickup, SplittableRandom random) {
    for (int attempt = 0; attempt < 8; attempt++) {
      double distance = 400 + 2_600 * random.nextDouble() * random.nextDouble();
      double angle = random.nextDouble(2 * Math.PI);
      double lat = pickup.lat() + distance * Math.cos(angle) / METERS_PER_LATITUDE_DEGREE;
      double lng =
          pickup.lng()
              + distance
                  * Math.sin(angle)
                  / (METERS_PER_LATITUDE_DEGREE * Math.cos(Math.toRadians(pickup.lat())));
      long cell = h3.latLngToCell(lat, lng, RESOLUTION);
      if (region.byId().containsKey(cell)) return new Position(cell, lat, lng);
    }
    var cell = region.byId().get(pickup.cell());
    return samplePosition(cell.id(), cell.center(), cell.boundary(), random);
  }

  enum City {
    MADRID(40.4168, -3.7038, 29, 32, 1.30),
    BARCELONA(41.3900, 2.1460, 23, 24, 1.27),
    VALENCIA(39.4750, -0.3950, 19, 14, 1.22),
    SEVILLA(37.3891, -5.9845, 18, 12, 1.25),
    ZARAGOZA(41.6488, -0.8891, 16, 10, 1.20),
    BILBAO(43.2630, -2.9350, 15, 8, 1.32);

    private final double lat;
    private final double lng;
    private final int radius;
    private final int weight;
    private final double routeFactor;

    City(double lat, double lng, int radius, int weight, double routeFactor) {
      this.lat = lat;
      this.lng = lng;
      this.radius = radius;
      this.weight = weight;
      this.routeFactor = routeFactor;
    }

    private boolean withinCoverage(LatLng point) {
      // Conservative synthetic coast cutoffs for the two Mediterranean service areas.
      return switch (this) {
        case BARCELONA -> point.lng <= 2.184 + 1.44 * (point.lat - 41.38);
        case VALENCIA -> point.lng <= -0.330 + .25 * (point.lat - 39.47);
        default -> true;
      };
    }
  }

  enum Vehicle {
    BIKE(14),
    E_BIKE(19),
    SCOOTER(24);

    private final int kmh;

    Vehicle(int kmh) {
      this.kmh = kmh;
    }
  }

  record Courier(City city, Position position, Vehicle vehicle) {
    int speedKmh() {
      return vehicle.kmh;
    }

    long deliveryEta(Delivery delivery) {
      return Math.round(
          pickupDepartureSeconds(delivery)
              + dropOffTravelSeconds(delivery)
              + DROP_OFF_SERVICE_SECONDS);
    }

    double approachSeconds(Delivery delivery) {
      return routeSeconds(position, delivery.pickup());
    }

    double pickupDepartureSeconds(Delivery delivery) {
      return Math.max(approachSeconds(delivery), delivery.readyInSeconds())
          + PICKUP_SERVICE_SECONDS;
    }

    double dropOffTravelSeconds(Delivery delivery) {
      return routeSeconds(delivery.pickup(), delivery.dropOff());
    }

    private double routeSeconds(Position from, Position to) {
      return from.distanceTo(to) * city.routeFactor * 3.6 / vehicle.kmh;
    }
  }

  record Delivery(City city, Position pickup, Position dropOff, int readyInSeconds) {}

  record Position(long cell, double lat, double lng) {
    double distanceTo(Position other) {
      double dLat = Math.toRadians(other.lat - lat) / 2;
      double dLng = Math.toRadians(other.lng - lng) / 2;
      double sinLat = Math.sin(dLat);
      double sinLng = Math.sin(dLng);
      double haversine =
          sinLat * sinLat
              + Math.cos(Math.toRadians(lat))
                  * Math.cos(Math.toRadians(other.lat))
                  * sinLng
                  * sinLng;
      return 12_742_000 * Math.asin(Math.sqrt(Math.min(1, haversine)));
    }
  }

  record Pair(int courier, int order) {}

  record Zone(Set<Long> orders, Set<Long> couriers) {}

  private record Region(City city, Map<Long, Cell> byId, List<Cell> cells, List<Cell> hotspots) {}

  private record Cell(long id, LatLng center, List<LatLng> boundary, List<Position> merchants) {}
}
