package gardening.adapters.http

import cats.syntax.either.*
import ox.supervised
import sttp.client3.*
import sttp.model.StatusCode
import sttp.tapir.server.netty.sync.NettySyncServer

import java.nio.file.{Files, Path}

class StaticSiteSeamIntegrationTest extends munit.FunSuite:
  test("should serve the built single-page app from a directory"):
    val directory = Files.createTempDirectory(Path.of("target"), "gardening-static")
    val index     = directory.resolve("index.html")
    val html      = "<!doctype html><title>Gardening</title>"

    try
      val _        = Files.writeString(index, html)
      val response = supervised:
        val binding = NettySyncServer().modifyConfig(_.noGracefulShutdown).host("127.0.0.1").port(0)
          .addEndpoint(StaticSite.endpoint(directory.toString)).start()
        try
          val backend = HttpClientSyncBackend()
          try sendIndexRequest(binding.port, backend)
          finally backend.close()
        finally binding.stop()

      assertEquals(response.code, StatusCode.Ok)
      assertEquals(response.body, html.asRight)
    finally
      val _ = Files.deleteIfExists(index)
      Files.delete(directory)

  private type TestBackend = SttpBackend[Identity, Any]

  @SuppressWarnings(Array("org.wartremover.warts.Any"))
  private def sendIndexRequest(port: Int, backend: TestBackend) =
    basicRequest.get(uri"http://127.0.0.1:$port/index.html").send(backend)
