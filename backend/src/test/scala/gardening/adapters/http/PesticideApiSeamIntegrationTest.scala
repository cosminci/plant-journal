package gardening.adapters.http

import cats.syntax.option.*
import gardening.TestIds.buildUuid
import gardening.domain.*
import gardening.ports.PesticideStore.{AddPesticideResult, ListPesticidesResult}
import gardening.usecases.PesticideCatalog
import gardening.usecases.PesticideCatalog.{ChangePesticideResult, FindUnavailablePesticidesResult}
import io.circe.parser.parse
import sttp.client3.testing.SttpBackendStub
import sttp.client3.{Response, SttpBackend, basicRequest}
import sttp.model.{StatusCode, Uri}
import sttp.shared.Identity
import sttp.tapir.server.stub.TapirStubInterpreter

import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.scalaUtilChainingOps

class PesticideApiSeamIntegrationTest extends munit.FunSuite:

  test("should list pesticides"):
    val pesticideId       = PesticideId(buildUuid(32))
    val pesticideData     = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val pesticide         = Pesticide(pesticideId, pesticideData, PesticideStatus.Active)
    val pesticideDataJson = """{"name":"Sulfur","type":"fungicide","info":"2g/L"}"""
    val expectedBody      = s"""[{"id":"${pesticideId.value}","data":$pesticideDataJson,"status":"active"}]"""
    val server            = buildPesticideApi(listResult = ListPesticidesResult.Listed(Vector(pesticide)))

    val listResponse = sendGetRequest(path = "/pesticides", server)

    assertResponse(listResponse, StatusCode.Ok, expectedBody)

  test("should add a pesticide"):
    val pesticideId       = PesticideId(buildUuid(32))
    val pesticideData     = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val pesticide         = Pesticide(pesticideId, pesticideData, PesticideStatus.Active)
    val pesticideDataJson = """{"name":"Sulfur","type":"fungicide","info":"2g/L"}"""
    val expectedBody      = s"""{"id":"${pesticideId.value}","data":$pesticideDataJson,"status":"active"}"""
    val refs              = Refs()
    val server            = buildPesticideApi(refs, addResult = AddPesticideResult.Added(pesticide))

    val addResponse = sendPostRequest(path = "/pesticides", pesticideDataJson, server)

    assertResponse(addResponse, StatusCode.Created, expectedBody)
    assertEquals(refs.addCalls.get(), Vector(pesticideData))

  test("should edit a pesticide and reject invalid identifiers, missing pesticides, and archived pesticides"):
    val pesticideId       = PesticideId(buildUuid(32))
    val pesticideData     = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val pesticide         = Pesticide(pesticideId, pesticideData, PesticideStatus.Active)
    val pesticideDataJson = """{"name":"Sulfur","type":"fungicide","info":"2g/L"}"""
    val expectedBody      = s"""{"id":"${pesticideId.value}","data":$pesticideDataJson,"status":"active"}"""
    val expectedCall      = EditPesticideCall(pesticideId = pesticideId, data = pesticideData)
    val pesticidePath     = s"/pesticides/${pesticideId.value}"
    val refs              = Refs()
    val server            = buildPesticideApi(refs, editResult = ChangePesticideResult.Updated(pesticide))
    val missingServer     = buildPesticideApi(refs, editResult = ChangePesticideResult.PesticideMissing)
    val archivedServer    = buildPesticideApi(refs, editResult = ChangePesticideResult.PesticideArchived)

    val editResponse     = sendPutRequest(pesticidePath, pesticideDataJson, server)
    val invalidResponse  = sendPutRequest(path = "/pesticides/not-a-uuid", pesticideDataJson, server)
    val missingResponse  = sendPutRequest(pesticidePath, pesticideDataJson, missingServer)
    val archivedResponse = sendPutRequest(pesticidePath, pesticideDataJson, archivedServer)

    assertResponse(editResponse, StatusCode.Ok, expectedBody)
    assertResponse(invalidResponse, StatusCode.BadRequest, body = """{"message":"invalid pesticide id"}""")
    assertResponse(missingResponse, StatusCode.NotFound, body = """{"message":"pesticide not found"}""")
    assertResponse(archivedResponse, StatusCode.Conflict, body = """{"message":"pesticide is archived"}""")
    assertEquals(refs.editCalls.get(), Vector(expectedCall, expectedCall, expectedCall))

  test("should archive a pesticide and reject invalid identifiers, missing pesticides, and already-archived pesticides"):
    val pesticideId           = PesticideId(buildUuid(32))
    val pesticideData         = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val archivedPesticide     = Pesticide(pesticideId, pesticideData, PesticideStatus.Archived)
    val pesticideDataJson     = """{"name":"Sulfur","type":"fungicide","info":"2g/L"}"""
    val expectedBody          = s"""{"id":"${pesticideId.value}","data":$pesticideDataJson,"status":"archived"}"""
    val archivePath           = s"/pesticides/${pesticideId.value}/archive"
    val refs                  = Refs()
    val server                = buildPesticideApi(refs, archiveResult = ChangePesticideResult.Updated(archivedPesticide))
    val missingServer         = buildPesticideApi(refs, archiveResult = ChangePesticideResult.PesticideMissing)
    val alreadyArchivedServer = buildPesticideApi(refs, archiveResult = ChangePesticideResult.PesticideArchived)

    val archiveResponse         = sendPostRequest(archivePath, body = "", server)
    val invalidResponse         = sendPostRequest(path = "/pesticides/not-a-uuid/archive", body = "", server)
    val missingResponse         = sendPostRequest(archivePath, body = "", missingServer)
    val alreadyArchivedResponse = sendPostRequest(archivePath, body = "", alreadyArchivedServer)

    assertResponse(archiveResponse, StatusCode.Ok, expectedBody)
    assertResponse(invalidResponse, StatusCode.BadRequest, body = """{"message":"invalid pesticide id"}""")
    assertResponse(missingResponse, StatusCode.NotFound, body = """{"message":"pesticide not found"}""")
    assertResponse(alreadyArchivedResponse, StatusCode.Conflict, body = """{"message":"pesticide is already archived"}""")
    assertEquals(refs.archiveCalls.get(), Vector(pesticideId, pesticideId, pesticideId))

  test("should reject malformed pesticide data without adding it"):
    val refs   = Refs()
    val server = buildPesticideApi(refs)

    val invalidTypeResponse = sendPostRequest(path = "/pesticides", body = """{"name":"Sulfur","type":"unknown","info":null}""", server)
    val missingNameResponse = sendPostRequest(path = "/pesticides", body = """{"type":"fungicide","info":null}""", server)

    assertEquals(invalidTypeResponse.code, StatusCode.BadRequest)
    assertEquals(missingNameResponse.code, StatusCode.BadRequest)
    assertEquals(refs.addCalls.get(), Vector.empty)

  test("should report pesticide storage failures without exposing their details"):
    val pesticideId       = PesticideId(buildUuid(32))
    val pesticideData     = PesticideData(PesticideName("Sulfur"), PesticideType.Fungicide, PesticideInfo("2g/L").some)
    val pesticideDataJson = """{"name":"Sulfur","type":"fungicide","info":"2g/L"}"""
    val pesticidePath     = s"/pesticides/${pesticideId.value}"
    val archivePath       = s"$pesticidePath/archive"
    val failure           = RuntimeException("private details")
    val refs              = Refs()
    val server            = buildPesticideApi(
      refs,
      listResult = ListPesticidesResult.Failure(failure),
      addResult = AddPesticideResult.Failure(failure),
      editResult = ChangePesticideResult.Failure(failure),
      archiveResult = ChangePesticideResult.Failure(failure)
    )

    val listResponse    = sendGetRequest(path = "/pesticides", server)
    val addResponse     = sendPostRequest(path = "/pesticides", pesticideDataJson, server)
    val editResponse    = sendPutRequest(pesticidePath, pesticideDataJson, server)
    val archiveResponse = sendPostRequest(archivePath, body = "", server)

    val readErrorBody    = """{"message":"pesticides could not be read"}"""
    val writeErrorBody   = """{"message":"pesticide could not be saved"}"""
    val archiveErrorBody = """{"message":"pesticide could not be archived"}"""
    assertResponse(listResponse, StatusCode.InternalServerError, readErrorBody)
    assertResponse(addResponse, StatusCode.InternalServerError, writeErrorBody)
    assertResponse(editResponse, StatusCode.InternalServerError, writeErrorBody)
    assertResponse(archiveResponse, StatusCode.InternalServerError, archiveErrorBody)
    assertEquals(refs.addCalls.get(), Vector(pesticideData))
    assertEquals(refs.editCalls.get(), Vector(EditPesticideCall(pesticideId, pesticideData)))
    assertEquals(refs.archiveCalls.get(), Vector(pesticideId))

  private type TestServer = SttpBackend[Identity, Any]

  @SuppressWarnings(Array("org.wartremover.warts.Any"))
  private def sendGetRequest(path: String, server: TestServer) =
    basicRequest.get(Uri.unsafeParse(s"http://test$path")).send(server)

  @SuppressWarnings(Array("org.wartremover.warts.Any"))
  private def sendPostRequest(path: String, body: String, server: TestServer) =
    basicRequest.post(Uri.unsafeParse(s"http://test$path")).body(body).contentType("application/json").send(server)

  @SuppressWarnings(Array("org.wartremover.warts.Any"))
  private def sendPutRequest(path: String, body: String, server: TestServer) =
    basicRequest.put(Uri.unsafeParse(s"http://test$path")).body(body).contentType("application/json").send(server)

  private def decodeJsonBody(response: Response[Either[String, String]]) = parseJson(response.body.merge)
  private def parseJson(value: String)                                   = parse(value).fold(error => fail(error.message), identity)
  private def assertResponse(response: Response[Either[String, String]], status: StatusCode, body: String): Unit =
    assertEquals(response.code -> decodeJsonBody(response), status -> parseJson(body))

  private case class EditPesticideCall(pesticideId: PesticideId, data: PesticideData)

  final private case class Refs():
    val addCalls     = AtomicReference(Vector.empty[PesticideData])
    val editCalls    = AtomicReference(Vector.empty[EditPesticideCall])
    val archiveCalls = AtomicReference(Vector.empty[PesticideId])

  @SuppressWarnings(Array("org.wartremover.warts.DefaultArguments"))
  private def buildPesticideApi(
      refs: Refs = Refs(),
      listResult: ListPesticidesResult = ListPesticidesResult.Failure(RuntimeException("unexpected pesticide read")),
      addResult: AddPesticideResult = AddPesticideResult.Failure(RuntimeException("unexpected pesticide add")),
      editResult: ChangePesticideResult = ChangePesticideResult.Failure(RuntimeException("unexpected pesticide edit")),
      archiveResult: ChangePesticideResult = ChangePesticideResult.Failure(RuntimeException("unexpected pesticide archive"))
  ) =
    val catalog = new PesticideCatalog:
      override def list: ListPesticidesResult                                                   = listResult
      override def findUnavailable(selected: Set[PesticideId]): FindUnavailablePesticidesResult =
        fail("pesticide endpoints must not check pesticide availability")
      override def add(data: PesticideData): AddPesticideResult =
        refs.addCalls.updateAndGet(_ :+ data).pipe(_ => addResult)
      override def edit(id: PesticideId, data: PesticideData): ChangePesticideResult =
        refs.editCalls.updateAndGet(_ :+ EditPesticideCall(pesticideId = id, data = data)).pipe(_ => editResult)
      override def archive(id: PesticideId): ChangePesticideResult =
        refs.archiveCalls.updateAndGet(_ :+ id).pipe(_ => archiveResult)
    TapirStubInterpreter(SttpBackendStub.synchronous).whenServerEndpointsRunLogic(PesticideApi.serverEndpoints(using catalog)).backend()
