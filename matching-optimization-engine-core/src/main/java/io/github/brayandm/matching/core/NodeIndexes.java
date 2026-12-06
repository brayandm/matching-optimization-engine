package io.github.brayandm.matching.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Function;
import java.util.function.Supplier;

final class NodeIndexes<ID, T> {
  private final Map<String, Index<ID, T, ?>> indexes = new ConcurrentHashMap<>();
  private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

  // Registration runs under the exclusive graph lock. Publish only after the backfill succeeds.
  <V, K> void create(
      String name,
      Function<? super T, ? extends K> extractor,
      Comparator<? super K> comparator,
      Map<ID, V> nodes,
      Function<V, T> value) {
    if (Objects.requireNonNull(name, "index name").isBlank()) {
      throw new IllegalArgumentException("Index name must not be blank");
    }
    if (indexes.containsKey(name))
      throw new IllegalArgumentException("Duplicate node index: " + name);
    var index = new Index<ID, T, K>(Objects.requireNonNull(extractor, "extractor"), comparator);
    nodes.forEach((id, node) -> index.add(id, index.key(value.apply(node))));
    indexes.put(name, index);
  }

  // Node changes hold the shared graph lock, so registration cannot race the empty fast path.
  void putNode(ID id, T value, Runnable change) {
    if (indexes.isEmpty()) {
      change.run();
      return;
    }

    lock.writeLock().lock();
    try {
      // Extract and validate every key before changing the node or any index.
      var updates = new ArrayList<Runnable>(indexes.size());
      indexes.values().forEach(index -> updates.add(index.prepareUpdate(id, value)));
      change.run();
      updates.forEach(Runnable::run);
    } finally {
      lock.writeLock().unlock();
    }
  }

  void removeNode(ID id, Runnable change) {
    if (indexes.isEmpty()) {
      change.run();
      return;
    }

    lock.writeLock().lock();
    try {
      change.run();
      indexes.values().forEach(index -> index.remove(id));
    } finally {
      lock.writeLock().unlock();
    }
  }

  Set<ID> find(String name, Set<?> keys) {
    Objects.requireNonNull(keys, "keys");
    return read(() -> get(name).find(keys));
  }

  Set<ID> find(String name, Object from, Object to) {
    Objects.requireNonNull(from, "lower bound");
    Objects.requireNonNull(to, "upper bound");
    return read(() -> get(name).find(from, to));
  }

  private Set<ID> read(Supplier<Set<ID>> query) {
    lock.readLock().lock();
    try {
      return query.get();
    } finally {
      lock.readLock().unlock();
    }
  }

  private Index<ID, T, ?> get(String name) {
    var index = indexes.get(Objects.requireNonNull(name, "index name"));
    if (index == null) throw new IllegalArgumentException("Unknown node index: " + name);
    return index;
  }

  private static final class Index<ID, T, K> {
    private final Function<? super T, ? extends K> extractor;
    private final Comparator<? super K> comparator;
    private final Map<K, Set<ID>> buckets;
    private final Map<ID, K> keysById = new HashMap<>();

    Index(Function<? super T, ? extends K> extractor, Comparator<? super K> comparator) {
      this.extractor = extractor;
      this.comparator = comparator;
      buckets = comparator == null ? new HashMap<>() : new TreeMap<>(comparator);
    }

    @SuppressWarnings({"EqualsWithItself", "ResultOfMethodCallIgnored"})
    K key(T value) {
      var key = Objects.requireNonNull(extractor.apply(value), "index key");
      // An empty TreeMap cannot validate the key during lookup.
      if (comparator != null) comparator.compare(key, key);
      // Verify comparisons with existing keys, or hashing, before applying a node change.
      buckets.get(key);
      return key;
    }

    Runnable prepareUpdate(ID id, T value) {
      var key = key(value);
      var previous = keysById.get(id);
      boolean sameKey =
          previous != null
              && (comparator == null
                  ? previous.equals(key)
                  : comparator.compare(previous, key) == 0);
      return () -> {
        if (!sameKey) {
          remove(id);
          add(id, key);
        }
      };
    }

    void add(ID id, K key) {
      buckets.computeIfAbsent(key, ignored -> new HashSet<>()).add(id);
      keysById.put(id, key);
    }

    void remove(ID id) {
      var key = keysById.remove(id);
      if (key == null) return;
      var ids = buckets.get(key);
      ids.remove(id);
      if (ids.isEmpty()) buckets.remove(key);
    }

    @SuppressWarnings("SuspiciousMethodCalls") // Index queries accept keys of unknown type.
    Set<ID> find(Set<?> keys) {
      var matches = new HashSet<ID>();
      try {
        for (var key : keys) {
          var ids = buckets.get(Objects.requireNonNull(key, "index key"));
          if (ids != null) matches.addAll(ids);
        }
      } catch (ClassCastException e) {
        throw new IllegalArgumentException("Incompatible ordered index key", e);
      }
      return Set.copyOf(matches);
    }

    @SuppressWarnings("unchecked") // The ordered map verifies keys against its comparator.
    Set<ID> find(Object from, Object to) {
      if (!(buckets instanceof NavigableMap<K, Set<ID>> ordered)) {
        throw new IllegalArgumentException("Range queries require an ordered index");
      }
      var matches = new HashSet<ID>();
      try {
        ordered.subMap((K) from, true, (K) to, true).values().forEach(matches::addAll);
      } catch (ClassCastException e) {
        throw new IllegalArgumentException("Incompatible ordered index bounds", e);
      }
      return Set.copyOf(matches);
    }
  }
}
