package io.github.brayandm.matching.benchmark;

import com.google.gson.Gson;
import com.uber.h3core.H3Core;
import com.uber.h3core.util.LatLng;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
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
  private static final int SAMPLE_RESOLUTION = 9;
  private static final Point CENTER = new Point(41.394, 2.163);
  private final List<Territory> territories;
  private final List<List<Cell>> rotations;
  private final List<Cell> cells;
  private final List<Cell> demand;
  private final Map<Long, Cell> byId;
  private final int municipalSamples;
  private final int coveredSamples;

  BarcelonaMap(int workers) throws IOException {
    var h3 = H3Core.newInstance();
    Shape[] shapes;
    try (var reader =
        new InputStreamReader(
            Objects.requireNonNull(
                BarcelonaMap.class.getResourceAsStream("/barcelona-territories.json")),
            StandardCharsets.UTF_8)) {
      shapes = new Gson().fromJson(reader, Shape[].class);
    }
    var samples = new HashSet<Long>();
    for (var shape : shapes) {
      for (var polygon : shape.polygons()) {
        samples.addAll(
            h3.polygonToCells(
                ring(polygon[0]),
                Arrays.stream(polygon).skip(1).map(BarcelonaMap::ring).toList(),
                SAMPLE_RESOLUTION));
      }
    }
    municipalSamples = samples.size();
    var places = new HashMap<Long, List<Point>>();
    var scores = new HashMap<Long, Integer>();
    for (long sample : samples.stream().sorted().toList()) {
      var coordinate = h3.cellToLatLng(sample);
      long child = h3.latLngToCell(coordinate.lat, coordinate.lng, RESOLUTION);
      long parent = h3.cellToParent(child, TERRITORY_RESOLUTION);
      var point = new Point(coordinate.lat, coordinate.lng);
      places.computeIfAbsent(child, ignored -> new ArrayList<>()).add(point);
      scores.merge(parent, weight(point), Integer::sum);
    }
    var available = connectedParents(h3, scores);
    if (workers < 1 || workers > available.size()) {
      throw new IllegalArgumentException(
          "--workers must be between 1 and "
              + available.size()
              + " for the Barcelona service area");
    }
    var selected = available.subList(0, workers);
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
      var locations = List.copyOf(places.getOrDefault(id, List.of()));
      sampleCount += locations.size();
      var cell =
          new Cell(
              id,
              owners.get(id),
              point,
              neighbors,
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
      var boundary =
          h3.cellToBoundary(parent).stream()
              .map(point -> new double[] {point.lat, point.lng})
              .toArray(double[][]::new);
      zones.add(
          new Territory(
              i,
              "Macro hex " + (i + 1),
              Long.toHexString(parent),
              children.get(i).stream().map(Long::toHexString).toList(),
              new double[][][][] {{boundary}}));
    }
    territories = List.copyOf(zones);
  }

  private static List<Long> connectedParents(H3Core h3, Map<Long, Integer> scores) {
    var selected = new ArrayList<Long>();
    var edge = new HashSet<Long>();
    var ranked =
        scores.keySet().stream()
            .sorted(
                Comparator.<Long>comparingInt(scores::get).reversed().thenComparingLong(id -> id))
            .toList();
    var remaining = new HashSet<>(ranked);
    while (!remaining.isEmpty()) {
      var next =
          ranked.stream()
              .filter(remaining::contains)
              .filter(id -> selected.isEmpty() || edge.contains(id))
              .findFirst();
      if (next.isEmpty()) break;
      long parent = next.get();
      selected.add(parent);
      remaining.remove(parent);
      edge.addAll(h3.gridDisk(parent, 1));
    }
    return List.copyOf(selected);
  }

  private static int weight(Point point) {
    long distance = point.manhattan(CENTER);
    return distance < 3_000 ? 5 : distance < 5_000 ? 3 : 1;
  }

  private static double bearing(LatLng from, LatLng to) {
    return Math.atan2(to.lng - from.lng, to.lat - from.lat);
  }

  private static List<LatLng> ring(double[][] points) {
    return Arrays.stream(points).map(p -> new LatLng(p[0], p[1])).toList();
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

  int municipalSamples() {
    return municipalSamples;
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
    int steps = random.nextInt(2, 9);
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
      List<Point> boundary,
      List<Point> locations) {
    Point sample(SplittableRandom random) {
      return locations.get(random.nextInt(locations.size()));
    }
  }

  private record Shape(String name, double[][][][] polygons) {}

  record Point(double lat, double lng) {
    long manhattan(Point other) {
      double north = (other.lat - lat) * 111_320;
      double east = (other.lng - lng) * 83_600;
      // Approximate trips on Barcelona's rotated street grid.
      return Math.round(Math.abs(.8 * east + .6 * north) + Math.abs(.8 * north - .6 * east));
    }
  }
}
