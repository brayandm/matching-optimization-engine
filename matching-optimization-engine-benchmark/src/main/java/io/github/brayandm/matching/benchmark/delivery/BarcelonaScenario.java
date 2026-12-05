package io.github.brayandm.matching.benchmark.delivery;

import static io.github.brayandm.matching.benchmark.delivery.BarcelonaDay.DAY;
import static io.github.brayandm.matching.benchmark.delivery.BarcelonaDay.EXAMPLE_START;

import io.github.brayandm.matching.benchmark.delivery.BarcelonaMap.Point;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRoutes.Order;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaScenario.Profile;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.stream.IntStream;

record BarcelonaScenario(List<Profile> fleet, Set<Integer> closeoutCouriers, List<Order> demand) {
  // Indexed by hour of day. A zero weight means no new orders in that hour.
  private static final int[] ORDER_WEIGHTS = {
    0, 0, 0, 0, 0, 0, 0, 0, 1, 2, 2, 3, 4, 7, 8, 6, 3, 3, 3, 5, 9, 10, 8, 0
  };
  private static final int[] EXAMPLE_SHIFT_SHARES = {10, 25, 15, 30, 20};
  private static final int EXAMPLE_SHIFT_SECONDS = 7 * 3600;
  private static final int EXAMPLE_LAST_SHIFT_START = 20 * 3600;
  private static final int MIN_PREPARATION_SECONDS = 5 * 60;
  private static final int MAX_PREPARATION_SECONDS = 30 * 60;

  static BarcelonaScenario generate(
      BarcelonaConfig config, BarcelonaMap map, int reservePerCell, boolean example) {
    var random = new SplittableRandom(config.seed());
    var courierRandom = random.split();
    var profiles = new ArrayList<Profile>();
    var closeout = new HashSet<Integer>();
    for (int id = 0; id < config.couriers(); id++) {
      var profile =
          example ? exampleProfile(map, id, courierRandom) : profile(map, id, courierRandom);
      profiles.add(profile);
      if (example && profile.start() >= EXAMPLE_LAST_SHIFT_START) closeout.add(id);
    }
    if (config.peakStaffing()) planPeakShifts(profiles);
    var reserveRandom = new SplittableRandom(config.seed());
    for (var cell : map.cells()) {
      for (int index = 0; index < reservePerCell; index++) {
        profiles.add(
            new Profile(
                profiles.size(),
                DAY,
                Integer.MAX_VALUE,
                cell.id(),
                cell.zone(),
                cell.sample(reserveRandom),
                14 + 5 * reserveRandom.nextInt(3)));
      }
    }
    var orders =
        IntStream.range(0, config.orders()).mapToObj(id -> order(map, id, random)).toList();
    return new BarcelonaScenario(List.copyOf(profiles), Set.copyOf(closeout), orders);
  }

  private static void planPeakShifts(List<Profile> profiles) {
    int hour = 3600;
    var originals = List.copyOf(profiles);
    var staffing = new int[ORDER_WEIGHTS.length];
    long totalSeconds = 0;
    for (var profile : originals) {
      totalSeconds += profile.end() - profile.start();
      for (int h = 0; h < staffing.length; h++) {
        staffing[h] += shiftCoverage(profile.start(), profile.end(), h);
      }
    }
    var target = new double[staffing.length];
    double secondsPerDemandUnit = (double) totalSeconds / IntStream.of(ORDER_WEIGHTS).sum();
    for (int h = 0; h < target.length; h++) {
      int previous = ORDER_WEIGHTS[(h + target.length - 1) % target.length];
      target[h] = (2 * ORDER_WEIGHTS[h] + previous) * secondsPerDemandUnit / 3;
    }
    for (int pass = 0; pass < 4; pass++) {
      for (var original : originals) {
        if (original.start() == 0) continue;
        var current = profiles.get(original.id());
        int duration = original.end() - original.start();
        int best = current.start();
        double bestScore = shiftScore(staffing, target, current, best);
        int earliest = Math.max(0, original.start() - 3 * hour);
        int latest = Math.min(DAY - duration, original.start() + 3 * hour);
        for (int start = earliest; start <= latest; start += hour / 2) {
          double score = shiftScore(staffing, target, current, start);
          if (score < bestScore) {
            bestScore = score;
            best = start;
          }
        }
        if (best == current.start()) continue;
        for (int h = 0; h < staffing.length; h++) {
          staffing[h] +=
              shiftCoverage(best, best + duration, h)
                  - shiftCoverage(current.start(), current.end(), h);
        }
        profiles.set(
            current.id(),
            new Profile(
                current.id(),
                best,
                best + duration,
                current.startCell(),
                current.zone(),
                current.origin(),
                current.speedKmh()));
      }
    }
  }

  private static double shiftScore(int[] staffing, double[] target, Profile current, int start) {
    int end = start + current.end() - current.start();
    double score = 0;
    for (int h = 0; h < staffing.length; h++) {
      double difference =
          staffing[h]
              - target[h]
              + shiftCoverage(start, end, h)
              - shiftCoverage(current.start(), current.end(), h);
      score += difference * difference;
    }
    return score;
  }

  private static int shiftCoverage(int start, int end, int hour) {
    return Math.max(0, Math.min(end, (hour + 1) * 3600) - Math.max(start, hour * 3600));
  }

  private static Profile profile(BarcelonaMap map, int id, SplittableRandom random) {
    int segment = random.nextInt(100);
    int start;
    int end;
    if (segment < 3) {
      start = 0;
      end = 7 * 3600;
    } else if (segment < 15) {
      start = 7 * 3600;
      end = 14 * 3600;
    } else if (segment < 45) {
      start = 11 * 3600;
      end = 17 * 3600;
    } else if (segment < 58) {
      start = 14 * 3600;
      end = 21 * 3600;
    } else {
      start = 17 * 3600;
      end = DAY;
    }
    int offset = random.nextInt(0, 45 * 60);
    return profileAt(
        map, id, start + (start == 0 ? 0 : offset), Math.min(DAY, end + offset), random);
  }

  private static Profile exampleProfile(BarcelonaMap map, int id, SplittableRandom random) {
    int shift = weightedIndex(EXAMPLE_SHIFT_SHARES, random);
    int start = EXAMPLE_START + shift * 3 * 3600 + random.nextInt(30 * 60);
    return profileAt(map, id, start, start + EXAMPLE_SHIFT_SECONDS, random);
  }

  private static Profile profileAt(
      BarcelonaMap map, int id, int start, int end, SplittableRandom random) {
    var cell = map.pickup(random);
    int speed =
        switch (random.nextInt(3)) {
          case 0 -> 14;
          case 1 -> 19;
          default -> 24;
        };
    return new Profile(id, start, end, cell.id(), cell.zone(), cell.sample(random), speed);
  }

  private static Order order(BarcelonaMap map, int id, SplittableRandom random) {
    int hour = weightedIndex(ORDER_WEIGHTS, random);
    int time = hour * 3600 + random.nextInt(3600);
    var pickup = map.pickup(random);
    var destination = map.dropOff(pickup, random);
    return new Order(
        id,
        time,
        time + random.nextInt(MIN_PREPARATION_SECONDS, MAX_PREPARATION_SECONDS + 1),
        pickup.id(),
        pickup.zone(),
        pickup.sample(random),
        destination.id(),
        destination.zone(),
        destination.sample(random));
  }

  private static int weightedIndex(int[] weights, SplittableRandom random) {
    int slot = random.nextInt(IntStream.of(weights).sum());
    int index = 0;
    while (slot >= weights[index]) {
      slot -= weights[index];
      index++;
    }
    return index;
  }

  record Profile(int id, int start, int end, long startCell, int zone, Point origin, int speedKmh) {
    Profile withHours(int start, int end) {
      return new Profile(id, start, end, startCell, zone, origin, speedKmh);
    }
  }
}
