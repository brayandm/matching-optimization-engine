package io.github.brayandm.matching.benchmark.delivery;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonSerializer;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaMap.Point;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRecording.Dispatch;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRecording.RecordedCell;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRoutes.Order;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaRoutes.Route;
import io.github.brayandm.matching.benchmark.delivery.BarcelonaScenario.Profile;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.zip.GZIPOutputStream;

record BarcelonaRecording(
    int version,
    String solver,
    int minRoundMillis,
    int maxOrders,
    int expandBeforeReadySeconds,
    int pickupWaitSeconds,
    boolean requireOnTime,
    boolean onTimeCost,
    boolean outerRingWhenReady,
    boolean latestPickupPriority,
    boolean crossZoneOrders,
    boolean peakStaffing,
    boolean jointDispatch,
    BarcelonaGrouping.Options grouping,
    String seed,
    int dayStart,
    double duration,
    int acceptedOrders,
    int pendingOrders,
    int territoryResolution,
    int cellResolution,
    int urbanSamples,
    int coveredSamples,
    double wallSeconds,
    double solverSeconds,
    List<BarcelonaMap.Territory> territories,
    List<RecordedCell> cells,
    List<Profile> couriers,
    List<Order> orders,
    List<Route> routes,
    List<Dispatch> dispatches) {
  void write(Path output) throws IOException {
    Files.createDirectories(output.getParent());
    var defaultJson = new Gson();
    JsonSerializer<Dispatch> dispatchJson =
        (dispatch, type, context) ->
            dispatch.status().equals("NO_NEARBY_COURIER")
                ? dispatch.compactCourierCheck()
                : defaultJson.toJsonTree(dispatch);
    var json = new GsonBuilder().registerTypeAdapter(Dispatch.class, dispatchJson).create();
    var temporary = Files.createTempFile(output.getParent(), "replay-", ".tmp");
    try {
      try (var file = Files.newOutputStream(temporary);
          var stream = output.toString().endsWith(".gz") ? new GZIPOutputStream(file) : file;
          var writer = new BufferedWriter(new OutputStreamWriter(stream, StandardCharsets.UTF_8))) {
        json.toJson(this, writer);
        writer.newLine();
      }
      Files.move(
          temporary, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  record RecordedCell(String id, int zone, Point point, List<Point> boundary) {}

  record Dispatch(
      double at,
      long round,
      int worker,
      String cell,
      int orders,
      int expandedOrders,
      int outerRingOrders,
      int couriers,
      int candidates,
      String status,
      double solveMs,
      List<Integer> routes,
      int conflicts) {
    // Checks without couriers omit their empty solver fields to keep the replay small.
    JsonArray compactCourierCheck() {
      var check = new JsonArray(7);
      check.add(at);
      check.add(round);
      check.add(worker);
      check.add(cell);
      check.add(orders);
      check.add(expandedOrders);
      check.add(outerRingOrders);
      return check;
    }
  }
}
