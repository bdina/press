package press.backend

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference
import org.junit.runner.RunWith
import org.scalatest.Assertion
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner
import scala.util.Try

@RunWith(classOf[JUnitRunner])
final class MainHealthcheckSpec extends AnyFunSuite, Matchers:
  private def withSingleResponseServer(response: String)(f: (Int, AtomicReference[String]) => Assertion): Assertion =
    val server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val receivedLine = new AtomicReference[String]("")
    val thread = new Thread(
      () => {
        try
          val client = server.accept()
          try
            val reader = new BufferedReader(new InputStreamReader(client.getInputStream, StandardCharsets.US_ASCII))
            val _ = receivedLine.compareAndSet("", Option(reader.readLine()).getOrElse(""))
            val out = client.getOutputStream
            out.write(response.getBytes(StandardCharsets.US_ASCII))
            out.flush()
          finally
            val _ = Try(client.close())
        catch
          case _: Exception => ()
      },
      "press-healthcheck-test-server"
    )
    thread.setDaemon(true)
    thread.start()
    try f(server.getLocalPort, receivedLine)
    finally
      val _ = Try(server.close())
      thread.join(2000)

  test("checkHealth returns true for HTTP 200 on /rest/server/get and maps wildcard hosts to loopback"):
    val _ = withSingleResponseServer("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}"): (port, reqLine) =>
      Main.checkHealth("0.0.0.0", port) shouldBe true
      reqLine.get() shouldBe "GET /rest/server/get HTTP/1.1"

    withSingleResponseServer("HTTP/1.0 200 OK\r\nContent-Length: 2\r\n\r\n{}"): (port, _) =>
      Main.checkHealth("::", port) shouldBe true

  test("checkHealth returns false for non-200 HTTP status"):
    withSingleResponseServer("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\n\r\n"): (port, _) =>
      Main.checkHealth("127.0.0.1", port) shouldBe false

  test("checkHealth returns false when port is unreachable"):
    val closedPort =
      val s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
      val p = s.getLocalPort
      s.close()
      p
    Main.checkHealth("127.0.0.1", closedPort, timeoutMs = 500) shouldBe false
