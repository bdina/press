package press.backend

import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.http.scaladsl.Http
import org.apache.pekko.stream.Materializer
import com.typesafe.config.ConfigFactory
import org.slf4j.LoggerFactory
import press.backend.api.PressRoutes
import press.backend.config.AppConfig
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner
import press.backend.logging.LoggingBootstrap
import press.backend.refresh.FeedRefreshScheduler
import scala.concurrent.Await
import scala.concurrent.ExecutionContextExecutor
import scala.concurrent.duration.DurationInt

object Main:
  lazy val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))

  def main(args: Array[String]): Unit =
    val rawConfig = ConfigFactory.load()
    LoggingBootstrap.install(rawConfig)
    val cfg = AppConfig(rawConfig)
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    press.backend.cache.PressCache.init(cfg.cache)
    given system: ActorSystem = ActorSystem("press", rawConfig)
    given ExecutionContextExecutor = system.dispatcher
    given Materializer = Materializer(system)
    val blockingEc = system.dispatchers.lookup("pekko.actor.press-blocking-dispatcher")
    val route = PressRoutes.build(ds, cfg, blockingEc)
    val refreshJob = FeedRefreshScheduler.start(ds, cfg, blockingEc)
    val binding =
      Await.result(Http().newServerAt(cfg.httpHost, cfg.httpPort).bind(route), 60.seconds)
    val port = binding.localAddress.getPort
    log.info(
      "PRESS {} listening on {}:{} refreshEnabled={}",
      cfg.appVersion,
      cfg.httpHost,
      port.toString,
      java.lang.Boolean.valueOf(cfg.refresh.enabled)
    )
    log.info("Open http://127.0.0.1:{}/ or http://localhost:{}/", port.toString, port.toString)
    log.info("Stop: Ctrl+C in this terminal.")
    val _ = sys.addShutdownHook:
      try
        refreshJob.foreach(_.cancel())
        val _ = Await.result(binding.unbind(), 10.seconds)
        val _ = Await.result(system.terminate(), 10.seconds)
      catch
        case e: Exception =>
          log.warn("shutdown hook error", e)
    try Thread.sleep(Long.MaxValue)
    catch
      case _: InterruptedException =>
        ()
