package press.backend.cache

import press.backend.metrics.CacheMetricsHooks

import java.util.LinkedHashMap
import java.util.Map as JMap
import scala.concurrent.duration.FiniteDuration

/**
 * A thread-safe, size-bounded LRU cache with optional time-to-live (TTL).
 * Implemented using Java standard library collections to ensure zero-overhead
 * GraalVM native image compatibility without reflection descriptors.
 */
final class LruCache[K, V](
  val maxEntries: Int,
  val ttl: Option[FiniteDuration] = None,
  val metrics: CacheMetricsHooks = CacheMetricsHooks.Noop
):
  private val ttlMs: Long = ttl.map(_.toMillis).getOrElse(0L)

  private final case class CacheEntry(value: V, createdAt: Long)

  private val lock = new Object
  private val map = new LinkedHashMap[K, CacheEntry](16, 0.75f, true):
    override protected def removeEldestEntry(eldest: JMap.Entry[K, CacheEntry]): Boolean =
      if super.size() > maxEntries then
        metrics.recordEviction()
        true
      else false

  def get(key: K): Option[V] =
    if maxEntries <= 0 then None
    else
      lock.synchronized:
        val entry = map.get(key)
        if entry == null then
          metrics.recordMiss()
          None
        else if ttlMs > 0 && (System.currentTimeMillis() - entry.createdAt > ttlMs) then
          val _ = map.remove(key)
          metrics.recordTtlExpired()
          metrics.recordMiss()
          None
        else
          metrics.recordHit()
          Some(entry.value)

  def put(key: K, value: V): Unit =
    if maxEntries > 0 then
      lock.synchronized:
        val _ = map.put(key, CacheEntry(value, System.currentTimeMillis()))

  def getOrElseUpdate(key: K)(compute: => V): V =
    get(key) match
      case Some(v) => v
      case None =>
        val v = compute
        put(key, v)
        v

  def invalidate(key: K): Unit =
    lock.synchronized:
      val _ = map.remove(key)

  def invalidateIf(predicate: (K, V) => Boolean): Unit =
    lock.synchronized:
      val it = map.entrySet().iterator()
      while it.hasNext do
        val e = it.next()
        if predicate(e.getKey, e.getValue.value) then
          it.remove()

  def invalidateAll(): Unit =
    lock.synchronized:
      map.clear()

  def size: Int =
    lock.synchronized:
      map.size()
