package gardening.adapters.http

import cats.syntax.either.*
import sttp.client3.*
import sttp.client3.testing.SttpBackendStub
import sttp.model.StatusCode
import sttp.tapir.server.stub.TapirStubInterpreter

class HealthApiSeamIntegrationTest extends munit.FunSuite:
  test("should report ok"):
    val backend =
      TapirStubInterpreter(SttpBackendStub.synchronous)
        .whenServerEndpoint(HealthApi.serverEndpoint)
        .thenRunLogic()
        .backend()

    val response = sendHealthRequest(backend)

    assertEquals(response.code, StatusCode.Ok)
    assertEquals(response.body, """{"status":"ok"}""".asRight)

  private type TestBackend = SttpBackend[Identity, Any]

  @SuppressWarnings(Array("org.wartremover.warts.Any"))
  private def sendHealthRequest(backend: TestBackend) =
    basicRequest.get(uri"http://test/health").send(backend)
