package io.github.brayandm.matching.benchmark;

import io.github.brayandm.matching.benchmark.CourierWorkload.Courier;
import io.github.brayandm.matching.benchmark.CourierWorkload.Delivery;
import io.github.brayandm.matching.benchmark.CourierWorkload.Pair;
import io.github.brayandm.matching.benchmark.CourierWorkload.Zone;
import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm.Status;
import io.github.brayandm.matching.core.options.MatchPreparationOptions;
import io.github.brayandm.matching.core.options.MatchPreparationOptions.NodeSelection;
import io.github.brayandm.matching.core.options.PairAssignmentCandidateOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.DefaultAssignmentCandidatePolicy;
import io.github.brayandm.matching.core.policies.MissingNodePolicy;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import io.github.brayandm.matching.core.policies.SnapshotLockPolicy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.ToLongFunction;

record CourierTrial(double loadSeconds, double elapsedSeconds, List<Sample> samples) {
  static CourierTrial run(
      CourierWorkload workload,
      List<Zone> zones,
      int population,
      int capacity,
      int workers,
      long seed,
      AlgorithmPolicy solver,
      Duration limit)
      throws Exception {
    return run(workload, zones, population, capacity, workers, seed, solver, limit, null);
  }

  static CourierTrial run(
      CourierWorkload workload,
      List<Zone> zones,
      int population,
      int capacity,
      int workers,
      long seed,
      AlgorithmPolicy solver,
      Duration limit,
      CourierReplay.Trace trace)
      throws Exception {
    long loading = System.nanoTime();
    var engine = workload.load(population, capacity, seed, trace);
    double loadSeconds = seconds(System.nanoTime() - loading);
    var ready = new CountDownLatch(workers);
    var go = new CountDownLatch(1);
    var samples = new Sample[zones.size()];
    long elapsed;
    try (var executor = Executors.newFixedThreadPool(workers)) {
      var tasks = new ArrayList<Future<Void>>();
      for (int worker = 0; worker < workers; worker++) {
        int offset = worker;
        tasks.add(
            executor.submit(
                () -> {
                  ready.countDown();
                  go.await();
                  for (int index = offset; index < zones.size(); index += workers) {
                    var zone = zones.get(index);
                    var request = trace == null ? null : trace.begin(index, offset, zone);
                    var sample = measure(engine, zone, solver, limit, request);
                    samples[index] = sample;
                    if (request != null) request.complete(sample);
                  }
                  return null;
                }));
      }
      ready.await();
      long start = System.nanoTime();
      if (trace != null) trace.start(start);
      go.countDown();
      for (var task : tasks) task.get();
      elapsed = System.nanoTime() - start;
    }
    var result = new CourierTrial(loadSeconds, seconds(elapsed), List.of(samples));
    result.verifyClaims(capacity);
    return result;
  }

  private static Sample measure(
      MatchingEngine<Integer, Courier, Integer, Delivery, Pair> engine,
      Zone zone,
      AlgorithmPolicy solver,
      Duration limit,
      CourierReplay.RequestTrace request) {
    long start = System.nanoTime();
    var orderIds = engine.findRightIdsByIndex("cell", zone.orders());
    var courierIds = engine.findLeftIdsByIndex("cell", zone.couriers());
    long lookedUp = System.nanoTime();
    if (request != null) request.lookup(courierIds.size(), orderIds.size(), lookedUp);
    if (orderIds.isEmpty() || courierIds.isEmpty()) return Sample.empty(lookedUp - start);

    var preparation =
        new MatchPreparationOptions<Integer, Integer>()
            .setLeftNodeSelection(NodeSelection.only(courierIds))
            .setRightNodeSelection(NodeSelection.only(orderIds))
            .setMissingNodePolicy(MissingNodePolicy.IGNORE)
            .setSnapshotMode(SnapshotLockPolicy.PER_ELEMENT_LOCK)
            .setDefaultAssignmentCandidates(DefaultAssignmentCandidatePolicy.EXCLUDE)
            .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME);
    var options =
        new SolveOptions()
            .setAlgorithm(solver)
            .setObjective(ObjectivePolicy.MAXIMIZE_COVERAGE_THEN_MINIMIZE_COST)
            .setTimeLimit(limit);
    var claimed = new ArrayList<Pair>();
    int[] generated = {0};
    try (var session = engine.createMatchingSession(preparation)) {
      long captured = System.nanoTime();
      if (request != null) request.captured(captured);
      session.generatePairAssignmentCandidates(
          new PairAssignmentCandidateOptions<Integer, Courier, Integer, Delivery, Pair>()
              .setAssignmentCandidateId(Pair::new)
              .setPairNodeCost(
                  (courier, order) -> {
                    generated[0]++;
                    return courier.deliveryEta(order);
                  }));
      long built = System.nanoTime();
      if (request != null) request.built(built);
      if (generated[0] == 0) {
        return new Sample(
            built - start,
            lookedUp - start,
            captured - lookedUp,
            built - captured,
            0,
            0,
            0,
            null,
            0,
            0,
            0,
            List.of());
      }
      var solved = session.solve(options);
      long finished = System.nanoTime();
      if (request != null) request.solved(finished);
      long offeredEtaSeconds = 0;
      long claimedEtaSeconds = 0;
      int proposed = 0;
      if (solved.result().isPresent()) {
        try (var result = solved.result().orElseThrow()) {
          for (var candidate : result.selectedAssignmentCandidates()) {
            proposed++;
            offeredEtaSeconds += candidate.cost();
            boolean accepted = result.consume(candidate.id());
            if (request != null) request.claim(candidate.id(), candidate.cost(), accepted);
            if (accepted) {
              claimed.add(candidate.id());
              claimedEtaSeconds += candidate.cost();
            }
          }
        }
      }
      long end = System.nanoTime();
      return new Sample(
          end - start,
          lookedUp - start,
          captured - lookedUp,
          built - captured,
          finished - built,
          end - finished,
          generated[0],
          solved.status(),
          proposed,
          offeredEtaSeconds,
          claimedEtaSeconds,
          claimed);
    }
  }

  long sum(ToLongFunction<Sample> field) {
    return samples.stream().mapToLong(field).sum();
  }

  double percentile(ToLongFunction<Sample> field, double fraction, boolean nonemptyOnly) {
    var ordered =
        samples.stream()
            .filter(s -> !nonemptyOnly || s.status() != null)
            .mapToLong(field)
            .toArray();
    if (ordered.length == 0) return 0;
    Arrays.sort(ordered);
    return ordered[(int) Math.ceil(ordered.length * fraction) - 1] / 1_000_000.0;
  }

  long count(Status status) {
    return samples.stream().filter(sample -> sample.status() == status).count();
  }

  private void verifyClaims(int capacity) {
    var orders = new HashSet<Integer>();
    var couriers = new HashMap<Integer, Integer>();
    for (var sample : samples) {
      for (var pair : sample.claimed()) {
        if (!orders.add(pair.order())
            || couriers.merge(pair.courier(), 1, Integer::sum) > capacity) {
          throw new IllegalStateException("The engine accepted a conflicting claim: " + pair);
        }
      }
    }
  }

  private static double seconds(long nanos) {
    return nanos / 1_000_000_000.0;
  }

  record Sample(
      long total,
      long lookup,
      long capture,
      long build,
      long solve,
      long claim,
      int edges,
      Status status,
      int proposed,
      long offeredEtaSeconds,
      long claimedEtaSeconds,
      List<Pair> claimed) {
    static Sample empty(long lookup) {
      return new Sample(lookup, lookup, 0, 0, 0, 0, 0, null, 0, 0, 0, List.of());
    }

    int claimedCount() {
      return claimed.size();
    }
  }
}
