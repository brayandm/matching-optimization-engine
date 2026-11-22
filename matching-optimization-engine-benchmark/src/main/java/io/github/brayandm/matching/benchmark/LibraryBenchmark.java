package io.github.brayandm.matching.benchmark;

import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.options.MatchPreparationOptions;
import io.github.brayandm.matching.core.options.MatchPreparationOptions.NodeSelection;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.AlgorithmPolicy;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import io.github.brayandm.matching.core.policies.SnapshotLockPolicy;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Measures indexed, scoped solves against a shared in-memory matching engine. */
public final class LibraryBenchmark {
  private static final int NODES_PER_SIDE_PER_BUCKET = 50;
  private static final int EDGES_PER_LEFT_NODE = 2;
  private static final int WARMUP_REQUESTS_PER_CASE = 4096;
  private static final String BUCKET_INDEX = "bucket";
  private static final int MAX_VIRTUAL_THREADS = 256;

  private LibraryBenchmark() {}

  public static void main(String[] args) throws Exception {
    if (args.length != 3) {
      throw new IllegalArgumentException("Expected node count, request count, and output CSV path");
    }
    int nodes = Integer.parseInt(args[0]);
    int requests = Integer.parseInt(args[1]);
    Path output = Path.of(args[2]);
    int nodesPerBucket = NODES_PER_SIDE_PER_BUCKET * 2;
    if (nodes < MAX_VIRTUAL_THREADS * nodesPerBucket
        || nodes % nodesPerBucket != 0
        || requests < MAX_VIRTUAL_THREADS
        || requests % MAX_VIRTUAL_THREADS != 0) {
      throw new IllegalArgumentException(
          "Use at least 25,600 nodes in multiples of 100 and requests in multiples of 256");
    }

    var runtime = Runtime.getRuntime();
    int nodesPerSide = nodes / 2;
    int bucketCount = nodes / nodesPerBucket;
    int graphEdges = nodesPerSide * EDGES_PER_LEFT_NODE;
    System.out.printf("Loading %,d nodes and %,d candidates%n", nodes, graphEdges);
    long loadStart = System.nanoTime();
    var engine = loadGraph(nodesPerSide);
    double loadSeconds = seconds(System.nanoTime() - loadStart);
    System.gc();
    long heapUsed = runtime.totalMemory() - runtime.freeMemory();
    System.out.printf(
        Locale.ROOT,
        "Graph ready in %.2f s, heap used after GC %.2f GiB%n",
        loadSeconds,
        heapUsed / (double) (1L << 30));

    var graph = new Graph(engine, bucketCount, loadSeconds, heapUsed);
    Files.createDirectories(output.toAbsolutePath().getParent());
    try (var writer = new PrintWriter(Files.newBufferedWriter(output))) {
      writer.println(
          "nodes,left_nodes,right_nodes,graph_candidates,buckets,nodes_per_request,"
              + "candidates_per_request,traffic,virtual_threads,warmup_requests,requests,elapsed_seconds,requests_per_second,"
              + "p50_ms,p95_ms,p99_ms,graph_load_seconds,heap_used_after_gc_bytes,max_heap_bytes,"
              + "available_processors,java_version,os,architecture,solver");
      runCase(graph, 1, 1, false, requests, writer);
      for (int workers : new int[] {32, MAX_VIRTUAL_THREADS}) {
        runCase(graph, 1, workers, false, requests, writer);
        runCase(graph, 1, workers, true, requests, writer);
      }
      runCase(graph, 5, 32, false, requests, writer);
      runCase(graph, 5, 32, true, requests, writer);
      if (writer.checkError()) {
        throw new IOException("Unable to write " + output);
      }
    }
    System.out.println("Results written to " + output);
  }

  private static MatchingEngine<Integer, Integer, Integer, Integer, Integer> loadGraph(
      int nodesPerSide) {
    var engine = new MatchingEngine<Integer, Integer, Integer, Integer, Integer>(v -> v, v -> v);
    engine.createLeftHashIndex(BUCKET_INDEX, bucket -> bucket);
    engine.createRightOrderedIndex(BUCKET_INDEX, bucket -> bucket);
    var options = new NodeOptions();
    for (int first = 0; first < nodesPerSide; first += NODES_PER_SIDE_PER_BUCKET) {
      Integer bucket = first / NODES_PER_SIDE_PER_BUCKET;
      for (int offset = 0; offset < NODES_PER_SIDE_PER_BUCKET; offset++) {
        Integer id = first + offset;
        engine.addLeftNode(id, bucket, options);
        engine.addRightNode(id, bucket, options);
      }
    }
    System.out.println("Nodes and indexes ready. Registering candidates.");
    for (int id = 0; id < nodesPerSide; id++) {
      int first = id - id % NODES_PER_SIDE_PER_BUCKET;
      int next = first + (id + 1 - first) % NODES_PER_SIDE_PER_BUCKET;
      engine.addPairNode(id * EDGES_PER_LEFT_NODE, id, id);
      engine.addPairNode(id * EDGES_PER_LEFT_NODE + 1, id, next);
    }
    return engine;
  }

  private static void runCase(
      Graph graph,
      int bucketsPerRequest,
      int workers,
      boolean hot,
      int requests,
      PrintWriter writer)
      throws Exception {
    int nodesPerSidePerRequest = bucketsPerRequest * NODES_PER_SIDE_PER_BUCKET;
    String traffic = hot ? "shared" : "disjoint";
    System.out.printf(
        "Warming up %s traffic, %,d nodes per request, %d virtual threads%n",
        traffic, nodesPerSidePerRequest * 2, workers);
    var batch = new RequestBatch(graph.engine(), graph.buckets(), bucketsPerRequest, workers, hot);
    batch.measure(WARMUP_REQUESTS_PER_CASE);
    var sample = batch.measure(requests);
    Arrays.sort(sample.latencies());
    double elapsed = seconds(sample.elapsedNanos());
    long p50 = percentile(sample.latencies(), 50);
    long p95 = percentile(sample.latencies(), 95);
    long p99 = percentile(sample.latencies(), 99);
    System.out.printf(
        Locale.ROOT,
        "%,.0f requests/s, p95 %.3f ms, p99 %.3f ms%n",
        requests / elapsed,
        millis(p95),
        millis(p99));
    var runtime = Runtime.getRuntime();
    int bucketCount = graph.buckets();
    writer.printf(
        Locale.ROOT,
        "%d,%d,%d,%d,%d,%d,%d,%s,%d,%d,%d,%.6f,%.2f,%.4f,%.4f,%.4f,%.4f,%d,%d,%d,%s,%s,%s,%s%n",
        bucketCount * NODES_PER_SIDE_PER_BUCKET * 2,
        bucketCount * NODES_PER_SIDE_PER_BUCKET,
        bucketCount * NODES_PER_SIDE_PER_BUCKET,
        bucketCount * NODES_PER_SIDE_PER_BUCKET * EDGES_PER_LEFT_NODE,
        bucketCount,
        nodesPerSidePerRequest * 2,
        nodesPerSidePerRequest * EDGES_PER_LEFT_NODE,
        traffic,
        workers,
        WARMUP_REQUESTS_PER_CASE,
        requests,
        elapsed,
        requests / elapsed,
        millis(p50),
        millis(p95),
        millis(p99),
        graph.loadSeconds(),
        graph.heapUsed(),
        runtime.maxMemory(),
        runtime.availableProcessors(),
        Runtime.version(),
        System.getProperty("os.name"),
        System.getProperty("os.arch"),
        AlgorithmPolicy.HOPCROFT_KARP.id());
    writer.flush();
  }

  private static long percentile(long[] sorted, int percentile) {
    return sorted[(int) Math.ceil(sorted.length * percentile / 100.0) - 1];
  }

  private static double seconds(long nanos) {
    return nanos / (double) TimeUnit.SECONDS.toNanos(1);
  }

  private static double millis(long nanos) {
    return nanos / (double) TimeUnit.MILLISECONDS.toNanos(1);
  }

  private record Graph(
      MatchingEngine<Integer, Integer, Integer, Integer, Integer> engine,
      int buckets,
      double loadSeconds,
      long heapUsed) {}

  private record Sample(long elapsedNanos, long[] latencies) {}

  private record RequestBatch(
      MatchingEngine<Integer, Integer, Integer, Integer, Integer> engine,
      int bucketCount,
      int bucketsPerRequest,
      int workers,
      boolean hot) {
    Sample measure(int requests) throws Exception {
      var ready = new CountDownLatch(workers);
      var start = new CountDownLatch(1);
      var latencies = new long[requests];
      int perWorker = requests / workers;
      try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
        var futures = new ArrayList<Future<?>>(workers);
        for (int worker = 0; worker < workers; worker++) {
          int lane = worker;
          futures.add(
              executor.submit(
                  () -> {
                    int windowCount = bucketCount / bucketsPerRequest;
                    int firstWindow = hot ? windowCount / 2 : lane * windowCount / workers;
                    int lastWindow = (lane + 1) * windowCount / workers;
                    ready.countDown();
                    start.await();
                    var solve = new SolveOptions().setAlgorithm(AlgorithmPolicy.HOPCROFT_KARP);
                    for (int request = 0; request < perWorker; request++) {
                      int window =
                          hot ? firstWindow : firstWindow + request % (lastWindow - firstWindow);
                      long began = System.nanoTime();
                      match(window * bucketsPerRequest, solve);
                      latencies[lane * perWorker + request] = System.nanoTime() - began;
                    }
                    return null;
                  }));
        }
        long began;
        try {
          ready.await();
          began = System.nanoTime();
        } finally {
          start.countDown();
        }
        for (var future : futures) {
          future.get();
        }
        return new Sample(System.nanoTime() - began, latencies);
      }
    }

    private void match(int firstBucket, SolveOptions solve) {
      int lastBucket = firstBucket + bucketsPerRequest - 1;
      Set<Integer> buckets = new HashSet<>();
      for (int bucket = firstBucket; bucket <= lastBucket; bucket++) {
        buckets.add(bucket);
      }
      var left = engine.findLeftIdsByIndex(BUCKET_INDEX, buckets);
      var right = engine.findRightIdsByIndex(BUCKET_INDEX, firstBucket, lastBucket);
      int expectedPairs = bucketsPerRequest * NODES_PER_SIDE_PER_BUCKET;
      if (left.size() != expectedPairs || right.size() != expectedPairs) {
        throw new IllegalStateException("Index returned an incomplete scope");
      }
      var preparation =
          new MatchPreparationOptions<Integer, Integer>()
              .setLeftNodeSelection(NodeSelection.only(left))
              .setRightNodeSelection(NodeSelection.only(right))
              .setSnapshotMode(SnapshotLockPolicy.PER_ELEMENT_LOCK)
              .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME);
      try (var session = engine.createMatchingSession(preparation)) {
        var result = session.solve(solve).result().orElseThrow();
        if (result.selectedAssignmentCandidates().size() != expectedPairs) {
          throw new IllegalStateException("Solver returned an incomplete matching");
        }
      }
    }
  }
}
