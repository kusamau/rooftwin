package io.github.kusamau.rooftwin.api.ingest;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Latest snapshot per device. In memory only: Lesson 4 moves this to Eclipse Ditto. */
public final class TwinState {

  private final Map<String, Snapshot> latest = new ConcurrentHashMap<>();

  /**
   * Stores a snapshot unless a newer observation is already held.
   *
   * @return true if the snapshot became the latest one
   */
  public boolean offer(Snapshot candidate) {
    Snapshot stored =
        latest.merge(
            candidate.serial(),
            candidate,
            (held, next) ->
                next.telemetry().observedAt().isAfter(held.telemetry().observedAt()) ? next : held);
    return stored == candidate;
  }

  /** Finds by serial number or by twin id (e.g. {@code mppt-1}). */
  public Optional<Snapshot> find(String id) {
    Snapshot bySerial = latest.get(id);
    if (bySerial != null) {
      return Optional.of(bySerial);
    }
    return latest.values().stream().filter(s -> s.telemetry().twinId().equals(id)).findFirst();
  }

  /** All snapshots, ordered by serial number. */
  public List<Snapshot> all() {
    return latest.values().stream().sorted((a, b) -> a.serial().compareTo(b.serial())).toList();
  }
}
