package io.github.brayandm.matching.benchmark.delivery;

import com.google.gson.Gson;
import com.uber.h3core.H3Core;
import com.uber.h3core.util.LatLng;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SplittableRandom;

final class BarcelonaMap {
  static final int TERRITORY_RESOLUTION = 7;
  static final int RESOLUTION = 8;
  static final int MAX_WORKERS = 16;
  private static final Point CENTER = new Point(41.394, 2.163);
  private final List<Territory> territories;
  private final List<List<Cell>> rotations;
  private final List<Cell> cells;
  private final List<Cell> demand;
  private final Map<Long, Cell> byId;
  private final int urbanSamples;
  private final int coveredSamples;

  BarcelonaMap(int workers) throws IOException {
    if (workers < 1 || workers > MAX_WORKERS) {
      throw new IllegalArgumentException("--workers must be between 1 and " + MAX_WORKERS);
    }
    var h3 = H3Core.newInstance();
    UrbanHex[] urbanHexes;
    try (var reader =
        new InputStreamReader(
            Objects.requireNonNull(
                BarcelonaMap.class.getResourceAsStream("/barcelona-urban-hexes.json")),
            StandardCharsets.UTF_8)) {
      urbanHexes = new Gson().fromJson(reader, UrbanHex[].class);
    }
    if (urbanHexes.length != MAX_WORKERS) {
      throw new IllegalStateException("The urban mask must contain " + MAX_WORKERS + " hexes");
    }
    int sampleCountAll = 0;
    var places = new HashMap<Long, List<Point>>();
    var selected = new ArrayList<Long>();
    for (int i = 0; i < urbanHexes.length; i++) {
      var hex = urbanHexes[i];
      sampleCountAll += hex.points().length;
      if (i >= workers) continue;
      selected.add(Long.parseUnsignedLong(hex.parent(), 16));
      for (var coordinates : hex.points()) {
        var point = new Point(coordinates[0], coordinates[1]);
        long child = h3.latLngToCell(point.lat(), point.lng(), RESOLUTION);
        places.computeIfAbsent(child, ignored -> new ArrayList<>()).add(point);
      }
    }
    urbanSamples = sampleCountAll;
    var owners = new HashMap<Long, Integer>();
    var children = new ArrayList<List<Long>>();
    for (int zone = 0; zone < selected.size(); zone++) {
      long parent = selected.get(zone);
      long centerChild = h3.cellToCenterChild(parent, RESOLUTION);
      var middle = h3.cellToLatLng(centerChild);
      var ordered = new ArrayList<>(h3.cellToChildren(parent, RESOLUTION));
      ordered.sort(
          Comparator.<Long>comparingInt(id -> id == centerChild ? 0 : 1)
              .thenComparingDouble(id -> bearing(middle, h3.cellToLatLng(id))));
      children.add(List.copyOf(ordered));
      for (long child : ordered) owners.put(child, zone);
    }
    var lookup = new HashMap<Long, Cell>();
    demand = new ArrayList<>();
    int sampleCount = 0;
    for (long id : owners.keySet().stream().sorted().toList()) {
      var coord = h3.cellToLatLng(id);
      var point = new Point(coord.lat, coord.lng);
      var neighbors = h3.gridDisk(id, 1).stream().filter(owners::containsKey).sorted().toList();
      var expandedNeighbors =
          h3.gridDisk(id, 2).stream().filter(owners::containsKey).sorted().toList();
      var outerNeighbors =
          h3.gridDisk(id, 3).stream().filter(owners::containsKey).sorted().toList();
      var locations = List.copyOf(places.getOrDefault(id, List.of()));
      sampleCount += locations.size();
      var cell =
          new Cell(
              id,
              owners.get(id),
              point,
              neighbors,
              expandedNeighbors,
              outerNeighbors,
              h3.cellToBoundary(id).stream().map(p -> new Point(p.lat, p.lng)).toList(),
              locations);
      lookup.put(id, cell);
      for (var location : locations) {
        for (int i = 0; i < weight(location); i++) demand.add(cell);
      }
    }
    coveredSamples = sampleCount;
    byId = Map.copyOf(lookup);
    cells = byId.values().stream().sorted(Comparator.comparingLong(Cell::id)).toList();
    rotations = children.stream().map(ids -> ids.stream().map(byId::get).toList()).toList();
    var zones = new ArrayList<Territory>();
    for (int i = 0; i < selected.size(); i++) {
      long parent = selected.get(i);
      var zoneCells = children.get(i);
      var polygons =
          h3.cellsToMultiPolygon(zoneCells, false).stream()
              .map(
                  polygon ->
                      polygon.stream()
                          .map(
                              ring ->
                                  ring.stream()
                                      .map(point -> new double[] {point.lat, point.lng})
                                      .toArray(double[][]::new))
                          .toArray(double[][][]::new))
              .toArray(double[][][][]::new);
      zones.add(
          new Territory(
              i,
              "Zone " + (i + 1),
              Long.toHexString(parent),
              zoneCells.stream().map(Long::toHexString).toList(),
              polygons));
    }
    territories = List.copyOf(zones);
  }

  static BarcelonaMap regional(int workers, long seed) throws IOException {
    return regional(workers, seed, 9);
  }

  static BarcelonaMap regional(int workers, long seed, int radius) throws IOException {
    var h3 = H3Core.newInstance();
    long origin = h3.latLngToCell(41.65, 0.65, RESOLUTION);
    return new BarcelonaMap(workers, h3, origin, seed, radius);
  }

  private BarcelonaMap(int workers, H3Core h3, long origin, long seed, int radius) {
    var center = h3.cellToLatLng(origin);
    var ids = h3.gridDisk(origin, radius);
    var sorted =
        ids.stream()
            .sorted(
                Comparator.<Long>comparingDouble(id -> bearing(center, h3.cellToLatLng(id)))
                    .thenComparingLong(Long::longValue))
            .toList();
    var region = new HashSet<>(ids);
    var lookup = new HashMap<Long, Cell>();
    var zones = new ArrayList<List<Cell>>();
    for (int zone = 0; zone < workers; zone++) zones.add(new ArrayList<>());
    var random = new SplittableRandom(seed);
    for (int index = 0; index < sorted.size(); index++) {
      long id = sorted.get(index);
      int zone = index * workers / sorted.size();
      var location = h3.cellToLatLng(id);
      var boundary = h3.cellToBoundary(id).stream().map(p -> new Point(p.lat, p.lng)).toList();
      var cell =
          new Cell(
              id,
              zone,
              new Point(location.lat, location.lng),
              h3.gridDisk(id, 1).stream().filter(region::contains).sorted().toList(),
              h3.gridDisk(id, 2).stream().filter(region::contains).sorted().toList(),
              h3.gridDisk(id, 3).stream().filter(region::contains).sorted().toList(),
              boundary,
              sampleCell(h3, id, boundary, random));
      lookup.put(id, cell);
      zones.get(zone).add(cell);
    }
    byId = Map.copyOf(lookup);
    cells = lookup.values().stream().sorted(Comparator.comparingLong(Cell::id)).toList();
    demand = cells;
    rotations = zones.stream().map(List::copyOf).toList();
    territories = List.of();
    urbanSamples = 0;
    coveredSamples = 0;
  }

  private static List<Point> sampleCell(
      H3Core h3, long id, List<Point> boundary, SplittableRandom random) {
    double south = boundary.stream().mapToDouble(Point::lat).min().orElseThrow();
    double north = boundary.stream().mapToDouble(Point::lat).max().orElseThrow();
    double west = boundary.stream().mapToDouble(Point::lng).min().orElseThrow();
    double east = boundary.stream().mapToDouble(Point::lng).max().orElseThrow();
    var points = new ArrayList<Point>();
    while (points.size() < 64) {
      var point = new Point(random.nextDouble(south, north), random.nextDouble(west, east));
      if (h3.latLngToCell(point.lat(), point.lng(), RESOLUTION) == id) points.add(point);
    }
    return List.copyOf(points);
  }

  private static int weight(Point point) {
    long distance = point.manhattan(CENTER);
    return distance < 3_000 ? 5 : distance < 5_000 ? 3 : 1;
  }

  private static double bearing(LatLng from, LatLng to) {
    double east = (to.lng - from.lng) * Math.cos(Math.toRadians(from.lat));
    double angle = Math.atan2(east, to.lat - from.lat);
    return angle < 0 ? angle + 2 * Math.PI : angle;
  }

  List<Territory> territories() {
    return territories;
  }

  List<Cell> cells() {
    return cells;
  }

  List<Cell> rotation(int zone) {
    return rotations.get(zone);
  }

  int urbanSamples() {
    return urbanSamples;
  }

  int coveredSamples() {
    return coveredSamples;
  }

  Cell cell(long id) {
    return byId.get(id);
  }

  Cell pickup(SplittableRandom random) {
    return demand.get(random.nextInt(demand.size()));
  }

  Cell dropOff(Cell from, SplittableRandom random) {
    Cell target = from;
    var visited = new HashSet<Long>();
    visited.add(from.id());
    int steps = random.nextInt(9);
    for (int step = 0; step < steps; step++) {
      var neighbors =
          target.neighbors().stream()
              .filter(id -> !visited.contains(id))
              .filter(id -> !cell(id).locations().isEmpty())
              .toList();
      if (neighbors.isEmpty()) break;
      long next = neighbors.get(random.nextInt(neighbors.size()));
      visited.add(next);
      target = cell(next);
    }
    return target;
  }

  record Territory(
      int id, String name, String parent, List<String> children, double[][][][] polygons) {}

  record Cell(
      long id,
      int zone,
      Point point,
      List<Long> neighbors,
      List<Long> expandedNeighbors,
      List<Long> outerNeighbors,
      List<Point> boundary,
      List<Point> locations) {
    Point sample(SplittableRandom random) {
      return locations.get(random.nextInt(locations.size()));
    }
  }

  private record UrbanHex(String parent, double[][] points) {}

  enum StreetGrid {
    REGIONAL(.8, .6),
    EIXAMPLE(Math.sqrt(.5), Math.sqrt(.5));

    private final double cos;
    private final double sin;

    StreetGrid(double cos, double sin) {
      this.cos = cos;
      this.sin = sin;
    }
  }

  record Point(double lat, double lng) {
    long manhattan(Point other) {
      return manhattan(other, StreetGrid.REGIONAL);
    }

    long manhattan(Point other, StreetGrid grid) {
      double north = (other.lat - lat) * 111_320;
      double east = (other.lng - lng) * 83_600;
      return Math.round(
          Math.abs(grid.cos * east + grid.sin * north)
              + Math.abs(grid.cos * north - grid.sin * east));
    }
  }
}
