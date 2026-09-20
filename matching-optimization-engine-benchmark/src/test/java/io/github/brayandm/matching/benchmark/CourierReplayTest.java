package io.github.brayandm.matching.benchmark;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.uber.h3core.H3Core;
import io.github.brayandm.matching.benchmark.CourierWorkload.City;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class CourierReplayTest {
  @Test
  void recordsActualClaimOutcomesAndEachDeliveryProjection() throws Exception {
    var workload = new CourierWorkload(H3Core.newInstance(), List.of(City.MADRID), 3);
    int population = 200;
    int requests = 12;
    int workers = 2;
    var trace = new CourierReplay.Trace(workload.cellShapes(), workers, requests, 1);
    var solver = AlgorithmPolicy.MIN_COST_MAX_FLOW;
    var trial =
        CourierTrial.run(
            workload,
            workload.requests(requests, 4271, 50),
            population,
            3,
            workers,
            4271,
            solver,
            Duration.ofSeconds(2),
            trace);
    var recording = trace.finish(solver, 3, 4271);
    var cells =
        recording.cells().stream().map(CourierReplay.CellShape::id).collect(Collectors.toSet());
    var claims =
        recording.requests().stream().flatMap(request -> request.claims().stream()).toList();

    assertEquals(population, recording.couriers().size());
    assertEquals(population, recording.orders().size());
    assertEquals(requests, recording.requests().size());
    assertTrue(recording.duration() >= recording.dispatchEnd());
    assertTrue(claims.stream().anyMatch(CourierReplay.Claim::accepted));
    assertEquals(
        trial.sum(CourierTrial.Sample::claimedCount),
        claims.stream().filter(CourierReplay.Claim::accepted).count());
    assertEquals(trial.sum(CourierTrial.Sample::proposed), claims.size());
    for (var request : recording.requests()) {
      assertTrue(cells.containsAll(request.ring()));
      assertTrue(request.ring().contains(request.cell()));
      assertTrue(request.start() <= request.lookup() && request.lookup() <= request.end());
      for (var claim : request.claims()) {
        assertTrue(claim.at() >= request.solved() && claim.at() <= request.end());
        assertTrue(claim.approach() <= claim.departure() && claim.departure() <= claim.arrival());
        assertTrue(claim.arrival() <= claim.eta());
        if (claim.accepted()) assertTrue(claim.at() + claim.eta() <= recording.duration());
      }
    }
  }
}
