package press.backend

import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.http.scaladsl.Http
import com.typesafe.config.ConfigFactory
import press.backend.api.PressRoutes
import press.backend.config.AppConfig
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner
import scala.concurrent.Await
import scala.concurrent.ExecutionContextExecutor
import scala.concurrent.duration.DurationInt
import scala.io.StdIn

object Main:
  def main(args: Array[String]): Unit =
    val cfg = AppConfig(ConfigFactory.load())
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    given system: ActorSystem = ActorSystem("press")
    given ExecutionContextExecutor = system.dispatcher
    val route = PressRoutes.build(ds, cfg)
    val binding =
      Await.result(Http().newServerAt(cfg.httpHost, cfg.httpPort).bind(route), 60.seconds)
    println(
      s"PRESS ${cfg.appVersion} http://${binding.localAddress.getHostString}:${binding.localAddress.getPort}/ — Enter to stop"
    )
    val _: String = StdIn.readLine()
    (Await.ready(binding.unbind(), 10.seconds): Unit)
    (Await.ready(system.terminate(), 10.seconds): Unit)
