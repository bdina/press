package press.backend.cache

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner
import press.backend.config.MetricsConfig
import press.backend.metrics.PressMetrics
import scala.concurrent.duration.*
import java.util.concurrent.{Executors, TimeUnit}

@RunWith(classOf[JUnitRunner])
final class LruCacheSpec extends AnyFunSuite, Matchers:

  test("stores items up to max capacity and retrieves them"):
    val cache = new LruCache[String, Int](maxEntries = 3)
    cache.put("a", 1)
    cache.put("b", 2)
    cache.put("c", 3)

    cache.size shouldBe 3
    cache.get("a") shouldBe Some(1)
    cache.get("b") shouldBe Some(2)
    cache.get("c") shouldBe Some(3)

  test("evicts least recently used item when capacity is exceeded"):
    val cache = new LruCache[String, Int](maxEntries = 2)
    cache.put("a", 1)
    cache.put("b", 2)

    // Access "a" to make it more recently used than "b"
    cache.get("a") shouldBe Some(1)

    // Add "c", which should evict "b"
    cache.put("c", 3)

    cache.size shouldBe 2
    cache.get("b") shouldBe None
    cache.get("a") shouldBe Some(1)
    cache.get("c") shouldBe Some(3)

  test("respects time to live expiration"):
    val cache = new LruCache[String, String](maxEntries = 10, ttl = Some(50.millis))
    cache.put("key", "value")
    cache.get("key") shouldBe Some("value")

    Thread.sleep(70)
    cache.get("key") shouldBe None

  test("getOrElseUpdate computes on miss and reuses on hit"):
    val cache = new LruCache[String, Int](maxEntries = 5)
    var counter = 0
    def compute(): Int =
      counter += 1
      counter

    cache.getOrElseUpdate("k")(compute()) shouldBe 1
    cache.getOrElseUpdate("k")(compute()) shouldBe 1
    counter shouldBe 1

  test("invalidates single key and all keys"):
    val cache = new LruCache[String, Int](maxEntries = 5)
    cache.put("k1", 10)
    cache.put("k2", 20)

    cache.invalidate("k1")
    cache.get("k1") shouldBe None
    cache.get("k2") shouldBe Some(20)

    cache.invalidateAll()
    cache.size shouldBe 0
    cache.get("k2") shouldBe None

  test("handles concurrent access safely"):
    val cache = new LruCache[Int, Int](maxEntries = 100)
    val pool = Executors.newFixedThreadPool(8)
    try
      val tasks = (1 to 1000).map: i =>
        new Runnable:
          def run(): Unit =
            cache.put(i % 120, i)
            val _ = cache.get(i % 120)
            if i % 10 == 0 then cache.invalidate(i % 120)

      tasks.foreach(pool.execute)
      pool.shutdown()
      pool.awaitTermination(5, TimeUnit.SECONDS) shouldBe true
      cache.size should be <= 100
    finally
      val _ = pool.shutdownNow()

  test("records hit, miss, eviction, and ttl expiration telemetry via CacheCounters"):
    val m = new PressMetrics(MetricsConfig.default)
    val cache = new LruCache[String, Int](maxEntries = 2, ttl = Some(40.millis), metrics = m.cacheEntryContent)
    cache.get("missing") shouldBe None
    cache.put("a", 1)
    cache.put("b", 2)
    cache.get("a") shouldBe Some(1)
    cache.put("c", 3) // evicts "b"
    Thread.sleep(60)
    cache.get("a") shouldBe None // TTL expired -> ttlExpired + miss

    val snap = m.registry.stats(reset = false)
    snap("cache.entry_content.hits").longValue() shouldBe 1L
    snap("cache.entry_content.misses").longValue() shouldBe 2L
    snap("cache.entry_content.evictions").longValue() shouldBe 1L
    snap("cache.entry_content.ttl_expired").longValue() shouldBe 1L
