package press.backend

import com.typesafe.config.ConfigFactory
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import org.apache.pekko.Done
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.actor.CoordinatedShutdown
import org.apache.pekko.http.scaladsl.Http
import org.apache.pekko.stream.Materializer
import org.slf4j.LoggerFactory
import press.backend.api.PressRoutes
import press.backend.cache.PressCache
import press.backend.config.AppConfig
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner
import press.backend.logging.LoggingBootstrap
import press.backend.metrics.PressMetrics
import press.backend.realtime.UiUpdateNotifier
import press.backend.refresh.FeedRefreshScheduler
import press.backend.service.FeedService
import scala.concurrent.Await
import scala.concurrent.ExecutionContextExecutor
import scala.concurrent.Future
import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.util.Try

object Main:
  lazy val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))

  private[backend] def checkHealth(host: String, port: Int, timeoutMs: Int = 2000): Boolean =
    Try {
      val targetHost = if host == "0.0.0.0" || host == "::" then "127.0.0.1" else host
      val socket = new Socket()
      try
        socket.connect(new InetSocketAddress(targetHost, port), timeoutMs)
        socket.setSoTimeout(timeoutMs)
        val out = socket.getOutputStream
        val req = s"GET /rest/server/get HTTP/1.1\r\nHost: $targetHost:$port\r\nConnection: close\r\n\r\n"
        out.write(req.getBytes(StandardCharsets.US_ASCII))
        out.flush()
        val reader = new BufferedReader(new InputStreamReader(socket.getInputStream, StandardCharsets.US_ASCII))
        val statusLine = Option(reader.readLine()).getOrElse("")
        statusLine.startsWith("HTTP/1.1 200") || statusLine.startsWith("HTTP/1.0 200")
      finally
        val _ = Try(socket.close())
    }.getOrElse(false)

  def main(args: Array[String]): Unit =
    val rawConfig = ConfigFactory.load()
    if args.contains("--healthcheck") then
      val cfg = AppConfig(rawConfig)
      val ok = checkHealth(cfg.httpHost, cfg.httpPort)
      System.exit(if ok then 0 else 1)

    LoggingBootstrap.install(rawConfig)
    val cfg = AppConfig(rawConfig)
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    val metrics = PressMetrics.init(cfg.metrics)
    val _ = PressCache.init(cfg.cache, metrics)
    val gaugeScopes = List(
      metrics.registerCacheSizeGauges(
        entryContentSize = () => PressCache.current.entryContent.size,
        entryGuidSize = () => PressCache.current.entryGuid.size,
        feedHttpStateSize = () => PressCache.current.feedHttpState.size,
        userSettingsSize = () => PressCache.current.userSettings.size,
        categoryTreeSize = () => PressCache.current.categoryTree.size,
        authBasicSize = () => PressCache.current.userAuthBasic.size,
        authApiKeySize = () => PressCache.current.userAuthApiKey.size,
        unreadStatsSize = () => PressCache.current.unreadStats.size
      ),
      metrics.registerSseGauges(
        activeSubscribers = () => UiUpdateNotifier.activeSubscriberCount,
        activeTokens = () => UiUpdateNotifier.activeTokenCount
      ),
      metrics.registerDataSourceGauges(ds),
      metrics.registerRuntimeGauges()
    )
    val _ = metrics.initializeJmxIfEnabled()
    val metricsReporter = metrics.startReporter()

    given system: ActorSystem = ActorSystem("press", rawConfig)
    given ExecutionContextExecutor = system.dispatcher
    given Materializer = Materializer(system)
    val blockingEc = system.dispatchers.lookup("pekko.actor.press-blocking-dispatcher")
    val refreshEc = system.dispatchers.lookup("pekko.actor.press-refresh-dispatcher")
    val route = PressRoutes.build(ds, cfg, blockingEc, metrics)
    val refreshJob = FeedRefreshScheduler.start(ds, cfg, refreshEc)
    val binding =
      Await.result(Http().newServerAt(cfg.httpHost, cfg.httpPort).bind(route), 60.seconds)
    val port = binding.localAddress.getPort
    log.info(
      "PRESS {} listening on {}:{} refreshEnabled={} metricsEnabled={}",
      cfg.appVersion,
      cfg.httpHost,
      port.toString,
      java.lang.Boolean.valueOf(cfg.refresh.enabled),
      java.lang.Boolean.valueOf(cfg.metrics.enabled)
    )
    log.info("Open http://127.0.0.1:{}/ or http://localhost:{}/", port.toString, port.toString)
    log.info("Stop: Ctrl+C in this terminal.")

    val shutdown = CoordinatedShutdown(system)
    shutdown.addTask(CoordinatedShutdown.PhaseServiceUnbind, "unbind-http") { () =>
      binding.unbind()
    }
    shutdown.addTask(CoordinatedShutdown.PhaseServiceRequestsDone, "stop-refresh-scheduler") { () =>
      Future.successful {
        refreshJob.foreach(_.cancel())
        Done
      }
    }
    shutdown.addTask(CoordinatedShutdown.PhaseServiceRequestsDone, "close-metrics-reporter") { () =>
      Future.successful {
        metricsReporter.foreach(r => Try(r.close()).failed.foreach(e => log.warn("metrics reporter close error", e)))
        gaugeScopes.foreach(s => Try(s.close()).failed.foreach(e => log.warn("metrics gauge scope close error", e)))
        Try(metrics.unregisterJmxIfEnabled()).failed.foreach(e => log.warn("metrics jmx unregister error", e))
        Done
      }
    }
    shutdown.addTask(CoordinatedShutdown.PhaseBeforeActorSystemTerminate, "flush-refresh-timestamps") { () =>
      Future.successful {
        Try(FeedService.flushPendingRefreshTimestamps(ds)) match
          case scala.util.Success(n) if n > 0 =>
            log.info("flushed {} pending feed refresh timestamps before shutdown", Integer.valueOf(n))
          case scala.util.Failure(e) =>
            log.warn("flush pending feed refresh timestamps error", e)
          case _ => ()
        Done
      }
    }
    shutdown.addTask(CoordinatedShutdown.PhaseActorSystemTerminate, "close-datasource") { () =>
      Future.successful {
        ds match
          case closeable: AutoCloseable =>
            Try(closeable.close()).failed.foreach(e => log.warn("datasource close error", e))
          case _ => ()
        Done
      }
    }

    val _ = Await.result(system.whenTerminated, Duration.Inf)
