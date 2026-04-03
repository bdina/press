package press.backend

import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.http.scaladsl.Http
import org.apache.pekko.stream.Materializer
import com.typesafe.config.ConfigFactory
import press.backend.api.PressRoutes
import press.backend.config.AppConfig
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner
import press.backend.refresh.FeedRefreshScheduler
import scala.concurrent.Await
import scala.concurrent.ExecutionContextExecutor
import scala.concurrent.duration.DurationInt

object Main:
  def main(args: Array[String]): Unit =
    val cfg = AppConfig(ConfigFactory.load())
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    given system: ActorSystem = ActorSystem("press")
    given ExecutionContextExecutor = system.dispatcher
    given Materializer = Materializer(system)
    val route = PressRoutes.build(ds, cfg)
    val refreshJob = FeedRefreshScheduler.start(ds, cfg)
    val binding =
      Await.result(Http().newServerAt(cfg.httpHost, cfg.httpPort).bind(route), 60.seconds)
    val port = binding.localAddress.getPort
    println(s"PRESS ${cfg.appVersion} listening on port $port")
    println(s"  Open: http://127.0.0.1:$port/ or http://localhost:$port/")
    println(s"  Backend in WSL, browser on Windows: use http://localhost:$port/")
    println("  Stop: Ctrl+C in this terminal.")
    val _ = sys.addShutdownHook:
      try
        refreshJob.foreach(_.cancel())
        val _ = Await.result(binding.unbind(), 10.seconds)
        val _ = Await.result(system.terminate(), 10.seconds)
      catch
        case _: Exception =>
          ()
    try Thread.sleep(Long.MaxValue)
    catch
      case _: InterruptedException =>
        ()
