package io.github.brayandm.matching.benchmark;

import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.options.MatchPreparationOptions;
import io.github.brayandm.matching.core.options.MatchPreparationOptions.NodeSelection;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import io.github.brayandm.matching.core.policies.NodeConsumptionPolicy;
import io.github.brayandm.matching.core.policies.ObjectivePolicy;
import io.github.brayandm.matching.core.policies.SnapshotLockPolicy;
import java.io.IOException;
import java.io.PrintWriter;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Measures indexed, scoped requests with a fixed-delay solver substitute. */
public final class EngineBenchmark {
  private static final long SEED = 0;
  private static final int NODES_PER_SIDE_PER_BUCKET = 100;
  private static final int BUCKETS_PER_REQUEST = 10;
  private static final int NODES_PER_SIDE_PER_REQUEST =
      BUCKETS_PER_REQUEST * NODES_PER_SIDE_PER_BUCKET;
  private static final int EDGES_PER_REGION = 10;
  private static final int EDGES_PER_LEFT_NODE = 2 * EDGES_PER_REGION;
  private static final int WARMUP_REQUESTS_PER_CASE = 4096;
  private static final int SOLVER_DELAY_MS =
      Integer.parseInt(System.getProperty("engineSolverDelayMs", "10"));
  private static final int HEAP_SAMPLE_MS = 10;
  private static final String BUCKET_INDEX = "bucket";

  private EngineBenchmark() {}

  public static void main(String[] args) throws Exception {
    if (SOLVER_DELAY_MS < 0) {
      throw new IllegalArgumentException("Solver delay must be non-negative");
    }
    if (args.length < 3) {
      throw new IllegalArgumentException(
          "Expected node count, request count, output CSV path, optional --compare-buckets,"
              + " and optional virtual thread counts");
    }
    int nodes = Integer.parseInt(args[0]);
    int requests = Integer.parseInt(args[1]);
    Path output = Path.of(args[2]);
    boolean compareBuckets = args.length > 3 && args[3].equals("--compare-buckets");
    int firstThreadArgument = compareBuckets ? 4 : 3;
    int[] threadCounts =
        args.length == firstThreadArgument
            ? new int[] {1, 32, 256}
            : Arrays.stream(args, firstThreadArgument, args.length)
                .mapToInt(Integer::parseInt)
                .toArray();
    int nodesPerBucket = NODES_PER_SIDE_PER_BUCKET * 2;
    if (nodes < BUCKETS_PER_REQUEST * nodesPerBucket || nodes % nodesPerBucket != 0) {
      throw new IllegalArgumentException("Use at least 2,000 nodes in multiples of 200");
    }
    if (Arrays.stream(threadCounts)
        .anyMatch(
            threads -> threads < 1 || threads > Math.min(requests, WARMUP_REQUESTS_PER_CASE))) {
      throw new IllegalArgumentException(
          "Use at least one request per virtual thread in both warm-up and measurement");
    }

    var runtime = Runtime.getRuntime();
    int nodesPerSide = nodes / 2;
    int bucketCount = nodes / nodesPerBucket;
    if (compareBuckets
        && Arrays.stream(threadCounts)
            .anyMatch(threads -> bucketCount / threads < BUCKETS_PER_REQUEST)) {
      throw new IllegalArgumentException("Exclusive traffic needs at least 10 buckets per thread");
    }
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
          "nodes,left_nodes,right_nodes,graph_candidates,buckets,seed,buckets_per_request,nodes_per_request,"
              + "virtual_threads,warmup_requests,requests,elapsed_seconds,requests_per_second,"
              + "p50_ms,p95_ms,p99_ms,graph_load_seconds,heap_used_after_gc_bytes,max_heap_bytes,"
              + "available_processors,java_version,os,architecture,solver_delay_ms,heap_peak_sampled_bytes,"
              + "index_p50_ms,engine_p95_ms,candidates_per_request_p50,candidates_per_request_p95,"
              + "bucket_mode");
      for (int workers : threadCounts) {
        runCase(graph, workers, requests, BucketMode.SHARED, writer);
        if (compareBuckets) {
          runCase(graph, workers, requests, BucketMode.EXCLUSIVE, writer);
        }
      }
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
    engine.createRightHashIndex(BUCKET_INDEX, bucket -> bucket);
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
    var random = new Random(SEED);
    var destinations = new int[EDGES_PER_LEFT_NODE];
    for (int id = 0; id < nodesPerSide; id++) {
      int bucketStart = id - id % NODES_PER_SIDE_PER_BUCKET;
      for (int edge = 0; edge < EDGES_PER_LEFT_NODE; edge++) {
        int right;
        do {
          if (edge < EDGES_PER_REGION) {
            right = bucketStart + random.nextInt(NODES_PER_SIDE_PER_BUCKET);
          } else {
            right = random.nextInt(nodesPerSide - NODES_PER_SIDE_PER_BUCKET);
            if (right >= bucketStart) {
              right += NODES_PER_SIDE_PER_BUCKET;
            }
          }
        } while (contains(destinations, edge, right));
        destinations[edge] = right;
        engine.addPairNode(id * EDGES_PER_LEFT_NODE + edge, id, right);
      }
    }
    return engine;
  }

  private static boolean contains(int[] values, int count, int value) {
    for (int index = 0; index < count; index++) {
      if (values[index] == value) {
        return true;
      }
    }
    return false;
  }

  private static void runCase(
      Graph graph, int workers, int requests, BucketMode bucketMode, PrintWriter writer)
      throws Exception {
    String mode = bucketMode.name().toLowerCase(Locale.ROOT);
    System.out.printf(
        "Warming up %,d nodes per request, %d virtual threads, %s buckets%n",
        NODES_PER_SIDE_PER_REQUEST * 2, workers, mode);
    var bucketIds = new ArrayList<Integer>(graph.buckets());
    for (int bucket = 0; bucket < graph.buckets(); bucket++) {
      bucketIds.add(bucket);
    }
    if (bucketMode == BucketMode.EXCLUSIVE) {
      Collections.shuffle(bucketIds, new Random(SEED));
    }
    var batch = new RequestBatch(graph.engine(), bucketIds, workers, bucketMode);
    var random = new Random(SEED);
    batch.measure(WARMUP_REQUESTS_PER_CASE, random);
    System.gc();
    var heap = ManagementFactory.getMemoryMXBean();
    var peakHeap = new AtomicLong(heap.getHeapMemoryUsage().getUsed());
    Sample sample;
    try (var sampler = Executors.newSingleThreadScheduledExecutor()) {
      var polling =
          sampler.scheduleAtFixedRate(
              () -> peakHeap.accumulateAndGet(heap.getHeapMemoryUsage().getUsed(), Math::max),
              0,
              HEAP_SAMPLE_MS,
              TimeUnit.MILLISECONDS);
      try {
        sample = batch.measure(requests, random);
        peakHeap.accumulateAndGet(heap.getHeapMemoryUsage().getUsed(), Math::max);
      } finally {
        polling.cancel(false);
      }
    }
    Arrays.sort(sample.latencies());
    Arrays.sort(sample.indexTimes());
    Arrays.sort(sample.engineTimes());
    Arrays.sort(sample.candidates());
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
        "%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.6f,%.2f,%.4f,%.4f,%.4f,%.4f,%d,%d,%d,%s,%s,%s,%d,%d,%.4f,%.4f,%d,%d,%s%n",
        bucketCount * NODES_PER_SIDE_PER_BUCKET * 2,
        bucketCount * NODES_PER_SIDE_PER_BUCKET,
        bucketCount * NODES_PER_SIDE_PER_BUCKET,
        bucketCount * NODES_PER_SIDE_PER_BUCKET * EDGES_PER_LEFT_NODE,
        bucketCount,
        SEED,
        BUCKETS_PER_REQUEST,
        NODES_PER_SIDE_PER_REQUEST * 2,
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
        SOLVER_DELAY_MS,
        peakHeap.get(),
        millis(percentile(sample.indexTimes(), 50)),
        millis(percentile(sample.engineTimes(), 95)),
        percentile(sample.candidates(), 50),
        percentile(sample.candidates(), 95),
        mode);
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

  private enum BucketMode {
    SHARED,
    EXCLUSIVE
  }

  private record Sample(
      long elapsedNanos,
      long[] latencies,
      long[] indexTimes,
      long[] engineTimes,
      long[] candidates) {}

  private static final class FixedDelaySolver implements MatchingAlgorithm {
    private long waitNanos;
    private int candidateCount;

    @Override
    public <LID, RID, CID> Solution<CID> solve(
        Problem<LID, RID, CID> problem, ObjectivePolicy objective) {
      candidateCount = problem.assignmentCandidates().size();
      if (problem.left().size() != NODES_PER_SIDE_PER_REQUEST
          || problem.right().size() != NODES_PER_SIDE_PER_REQUEST
          || candidateCount < NODES_PER_SIDE_PER_REQUEST * EDGES_PER_REGION
          || candidateCount > NODES_PER_SIDE_PER_REQUEST * EDGES_PER_LEFT_NODE) {
        throw new IllegalStateException("Prepared problem does not match the selected scope");
      }
      long began = System.nanoTime();
      try {
        Thread.sleep(SOLVER_DELAY_MS);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Benchmark request interrupted", interrupted);
      }
      waitNanos = System.nanoTime() - began;
      return new Solution<>(Status.FEASIBLE, Map.of());
    }
  }

  private record RequestBatch(
      MatchingEngine<Integer, Integer, Integer, Integer, Integer> engine,
      List<Integer> bucketIds,
      int workers,
      BucketMode bucketMode) {
    Sample measure(int requests, Random random) throws Exception {
      var selections = new ArrayList<Set<Integer>>(requests);
      for (int worker = 0; worker < workers; worker++) {
        int firstRequest = boundary(requests, worker);
        int endRequest = boundary(requests, worker + 1);
        List<Integer> pool = bucketIds;
        if (bucketMode == BucketMode.EXCLUSIVE) {
          pool =
              bucketIds.subList(
                  boundary(bucketIds.size(), worker), boundary(bucketIds.size(), worker + 1));
        }
        for (int request = firstRequest; request < endRequest; request++) {
          var buckets = new HashSet<Integer>();
          while (buckets.size() < BUCKETS_PER_REQUEST) {
            buckets.add(pool.get(random.nextInt(pool.size())));
          }
          selections.add(buckets);
        }
      }
      var ready = new CountDownLatch(workers);
      var start = new CountDownLatch(1);
      var latencies = new long[requests];
      var indexTimes = new long[requests];
      var engineTimes = new long[requests];
      var candidates = new long[requests];
      try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
        var futures = new ArrayList<Future<?>>(workers);
        for (int worker = 0; worker < workers; worker++) {
          int firstRequest = boundary(requests, worker);
          int endRequest = boundary(requests, worker + 1);
          futures.add(
              executor.submit(
                  () -> {
                    var solver = new FixedDelaySolver();
                    var solve = new SolveOptions().setSolver(solver);
                    ready.countDown();
                    start.await();
                    for (int sample = firstRequest; sample < endRequest; sample++) {
                      var buckets = selections.get(sample);
                      long began = System.nanoTime();
                      indexTimes[sample] = match(buckets, solve);
                      latencies[sample] = System.nanoTime() - began;
                      engineTimes[sample] = latencies[sample] - solver.waitNanos;
                      candidates[sample] = solver.candidateCount;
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
        return new Sample(
            System.nanoTime() - began, latencies, indexTimes, engineTimes, candidates);
      }
    }

    private int boundary(int count, int worker) {
      return (int) ((long) worker * count / workers);
    }

    private long match(Set<Integer> buckets, SolveOptions solve) {
      long indexStart = System.nanoTime();
      var left = engine.findLeftIdsByIndex(BUCKET_INDEX, buckets);
      var right = engine.findRightIdsByIndex(BUCKET_INDEX, buckets);
      long indexTime = System.nanoTime() - indexStart;
      if (left.size() != NODES_PER_SIDE_PER_REQUEST || right.size() != NODES_PER_SIDE_PER_REQUEST) {
        throw new IllegalStateException("Index returned an incomplete scope");
      }
      var preparation =
          new MatchPreparationOptions<Integer, Integer>()
              .setLeftNodeSelection(NodeSelection.only(left))
              .setRightNodeSelection(NodeSelection.only(right))
              .setSnapshotMode(SnapshotLockPolicy.PER_ELEMENT_LOCK)
              .setNodeConsumptionPolicy(NodeConsumptionPolicy.MANUAL_CONSUME);
      try (var session = engine.createMatchingSession(preparation);
          var result = session.solve(solve).result().orElseThrow()) {
        if (!result.selectedAssignmentCandidates().isEmpty()) {
          throw new IllegalStateException("Fixed-delay solver returned assignments");
        }
      }
      return indexTime;
    }
  }
}
