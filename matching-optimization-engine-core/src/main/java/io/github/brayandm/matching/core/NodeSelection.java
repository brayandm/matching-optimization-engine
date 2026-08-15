package io.github.brayandm.matching.core;

import java.util.Set;

/**
 * Immutable selection of all nodes or an explicit set of node IDs on one side of a match.
 *
 * @param <ID> the node ID type
 */
public final class NodeSelection<ID> {
  private final boolean all;
  private final Set<ID> ids;

  private NodeSelection(boolean all, Set<ID> ids) {
    this.all = all;
    this.ids = ids;
  }

  /**
   * Selects all nodes on a side.
   *
   * @param <ID> the node ID type
   * @return the selection
   */
  public static <ID> NodeSelection<ID> all() {
    return new NodeSelection<>(true, Set.of());
  }

  /**
   * Selects only the supplied IDs. An empty set selects zero nodes.
   *
   * @param <ID> the node ID type
   * @param ids the IDs to select
   * @return the selection with a defensive copy of the IDs
   * @throws NullPointerException if the set or any ID is null
   */
  public static <ID> NodeSelection<ID> only(Set<ID> ids) {
    return new NodeSelection<>(false, Set.copyOf(ids));
  }

  /**
   * Returns whether this selection includes all nodes on its side.
   *
   * @return whether all nodes are selected
   */
  public boolean isAll() {
    return all;
  }

  /**
   * Returns the explicitly selected IDs.
   *
   * @return an immutable set, empty for an all-nodes selection
   */
  public Set<ID> getIds() {
    return ids;
  }
}
