package gardening.adapters.http

import gardening.TestIds.buildUuid
import gardening.ports.OperationStore.{GetOperationDateRangeResult, GetOperationsResult, EditOperationResult, InvalidOperationReferences}
import gardening.usecases.OperationLedger.{LogOperationResult, DeleteOperationResult}
import cats.syntax.option.*
import gardening.domain.*
import gardening.domain.operations.*
import gardening.usecases.OperationLedger
import io.circe.parser.parse
import io.github.iltotore.iron.autoRefine
import sttp.client3.testing.SttpBackendStub
import sttp.client3.{Response, SttpBackend, UriContext, basicRequest}
import sttp.model.{StatusCode, Uri}
import sttp.shared.Identity
import sttp.tapir.server.stub.TapirStubInterpreter

import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.*

class OperationApiSeamIntegrationTest extends munit.FunSuite:

  private val date           = Instant.parse("2026-01-01T00:00:00Z")
  private val perliteId      = SubstrateComponentId(buildUuid(3))
  private val pesticideId    = PesticideId(buildUuid(32))
  private val otherPesticide = PesticideId(buildUuid(31))
  private val substrate      = Substrate.of(List(SubstratePart(perliteId, 100))).getOrElse(fail("invalid substrate"))
  private val plantId        = PlantId("p1")
  private val care           = OperationDetails.Care(Set(ActionType.Watered, ActionType.Pruned), Set.empty, MoistureLevel.Wet, Note("dry").some)
  private val repot          = OperationDetails.Repot(substrate, Note("fresh").some)
  private val careOperation  = Operation(OperationId("care"), plantId, date, care.copy(pesticides = Set(pesticideId, otherPesticide)))
  private val repotOperation = Operation(OperationId("repot"), plantId, date.plusSeconds(1), repot)
  private val careRequest    = """{"kind":"care","actions":["watered","pruned"],"pesticides":[],"moisture":"wet","notes":"dry"}"""
  private val repotRequest   =
    s"""{"kind":"repot","substrate":[{"componentId":"${perliteId.value}","share":100}],"notes":"fresh"}"""
  private val loggedCareRequest = s"""{"plantId":"${plantId.value}","date":"$date","details":$careRequest}"""
  private val operationsJson    =
    s"""{"operations":[{"id":"care","plantId":"p1","date":"2026-01-01T00:00:00Z","details":{"kind":"care","actions":["pruned","watered"],"pesticides":["${otherPesticide.value}","${pesticideId.value}"],"moisture":"wet","notes":"dry"}},{"id":"repot","plantId":"p1","date":"2026-01-01T00:00:01Z","details":{"kind":"repot","substrate":[{"componentId":"${perliteId.value}","share":100}],"notes":"fresh"}}],"hasNextPage":true}"""
  private val repotJson =
    s"""{"id":"repot","plantId":"p1","date":"2026-01-01T00:00:01Z","details":{"kind":"repot","substrate":[{"componentId":"${perliteId.value}","share":100}],"notes":"fresh"}}"""
  test("should return the requested plant's care history"):
    val refs        = Refs()
    val getOpResult = GetOperationsResult.Read(OperationPage(Vector(careOperation, repotOperation), hasNextPage = true))

    val server             = buildOperationApi(refs, getOperationsResult = getOpResult)
    val operationsResponse = sendGetOperationsRequest(server)

    assertEquals(operationsResponse.code -> decodeJsonBody(operationsResponse), StatusCode.Ok -> parseJson(operationsJson))
    assertEquals(refs.requestedWindows.get(), Vector(OperationWindow(offset = 3, size = 10)))

  test("should reject invalid operation windows"):
    val server = buildOperationApi()

    assertEquals(sendGetRequest(path = "/operations?offset=0&pageSize=3", server).code, StatusCode.BadRequest)
    assertEquals(sendGetRequest(path = "/operations?plantId=", server).code, StatusCode.BadRequest)
    assertEquals(sendGetOperationsRequest(server, offset = -1, pageSize = 3).code, StatusCode.BadRequest)
    assertEquals(sendGetOperationsRequest(server, offset = 0, pageSize = 0).code, StatusCode.BadRequest)
    assertEquals(sendGetOperationsRequest(server, offset = 0, pageSize = 10).code, StatusCode.Ok)
    assertEquals(sendGetOperationsRequest(server, offset = 0, pageSize = 11).code, StatusCode.BadRequest)

  test("should use the recent-operation window by default"):
    val refs     = Refs()
    val response = sendGetRequest(path = s"/operations?plantId=${plantId.value}", buildOperationApi(refs))

    assertEquals(response.code, StatusCode.Ok)
    assertEquals(refs.requestedWindows.get(), Vector(OperationWindow(offset = 0, size = 3)))

  test("should expose the entire recorded date range or an explicit empty history"):
    val lastDate      = date.plusSeconds(60)
    val rangePath     = s"/operations/date-range?plantId=${plantId.value}"
    val recordedRange = OperationDateRange.fromDates(List(date, lastDate))

    val recordedRefs   = Refs()
    val recordedServer = buildOperationApi(recordedRefs, operationDateRangeResult = GetOperationDateRangeResult.Read(recordedRange))

    val recordedResponse = sendGetRequest(rangePath, recordedServer)
    val emptyResponse    = sendGetRequest(rangePath, buildOperationApi())

    val recordedJson     = s"""{"kind":"recorded","first":"$date","last":"$lastDate"}"""
    val expectedRecorded = StatusCode.Ok         -> parseJson(recordedJson)
    val actualRecorded   = recordedResponse.code -> decodeJsonBody(recordedResponse)
    val expectedEmpty    = StatusCode.Ok         -> parseJson("""{"kind":"empty"}""")
    val actualEmpty      = emptyResponse.code    -> decodeJsonBody(emptyResponse)
    assertEquals(actualRecorded, expectedRecorded)
    assertEquals(actualEmpty, expectedEmpty)
    assertEquals(recordedRefs.requestedDateRanges.get(), Vector(plantId))
    assertEquals(recordedRefs.requestedWindows.get(), Vector.empty)

  test("should distinguish an unknown plant from a failed date-range read"):
    val rangePath     = s"/operations/date-range?plantId=${plantId.value}"
    val missingServer = buildOperationApi(operationDateRangeResult = GetOperationDateRangeResult.PlantMissing)
    val failedServer  = buildOperationApi(operationDateRangeResult = GetOperationDateRangeResult.ReadFailed(RuntimeException("secret")))

    val missingResponse = sendGetRequest(rangePath, missingServer)
    val failedResponse  = sendGetRequest(rangePath, failedServer)

    val expectedMissing = StatusCode.NotFound            -> parseJson("""{"message":"plant not found"}""")
    val expectedFailed  = StatusCode.InternalServerError -> parseJson("""{"message":"operation dates could not be read"}""")
    val actualMissing   = missingResponse.code           -> decodeJsonBody(missingResponse)
    val actualFailed    = failedResponse.code            -> decodeJsonBody(failedResponse)
    assertEquals(actualMissing, expectedMissing)
    assertEquals(actualFailed, expectedFailed)

  test("should expose invalid care actions as 422"):
    val server   = buildOperationApi(logOperationResult = LogOperationResult.InvalidReferences(InvalidOperationReferences.InvalidCareActions))
    val response = sendPostRequest(path = "/operations", loggedCareRequest, server)
    val expected = parseJson("""{"message":"pesticides require the pesticide action; noAction must be exclusive"}""")
    assertEquals(response.code -> decodeJsonBody(response), StatusCode.UnprocessableEntity -> expected)

  test("should reject new operations on archived plants with a conflict"):
    val server = buildOperationApi(logOperationResult = LogOperationResult.PlantArchived)

    val response = sendPostRequest(path = "/operations", loggedCareRequest, server)

    val expected = StatusCode.Conflict -> parseJson("""{"message":"plant already archived"}""")
    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should report when logging is attempted for an unknown plant"):
    val server = buildOperationApi(logOperationResult = LogOperationResult.PlantMissing)

    val response = sendPostRequest(path = "/operations", loggedCareRequest, server)

    val expected = StatusCode.NotFound -> parseJson("""{"message":"plant not found"}""")
    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should log care and replace the details of an existing repot"):
    val refs   = Refs()
    val server = buildOperationApi(refs, editOperationResult = EditOperationResult.Edited(repotOperation))

    val logResponse  = sendPostRequest(path = "/operations", loggedCareRequest, server)
    val editResponse = sendPutRequest(path = s"/operations/${repotOperation.id.value}", repotRequest, server)

    assertEquals(logResponse.code  -> decodeJsonBody(logResponse), StatusCode.Created -> parseJson("""{"id":"logged"}"""))
    assertEquals(editResponse.code -> decodeJsonBody(editResponse), StatusCode.Ok     -> parseJson(repotJson))
    assertEquals(refs.logOperationCalls.get(), Vector(LogOperationCall(plantId, date, care)))
    assertEquals(refs.editedOperations.get(), Vector(repotOperation.id -> repot))

  test("should reject invalid or missing operation input without logging an operation"):
    val invalidDetails = List(
      """{"kind":"care","actions":["misted"],"pesticides":[],"moisture":"wet","notes":null}""",
      """{"kind":"care","actions":[],"pesticides":["not-a-uuid"],"moisture":"wet","notes":null}""",
      """{"kind":"repot","substrate":[],"notes":null}""",
      s"""{"kind":"repot","substrate":[{"componentId":"${perliteId.value}","share":0}],"notes":null}""",
      s"""{"kind":"repot","substrate":[{"componentId":"${perliteId.value}","share":50},{"componentId":"${perliteId.value}","share":50}],"notes":null}""",
      s"""{"kind":"repot","substrate":[{"componentId":"${perliteId.value}","share":60},{"componentId":"${buildUuid(4)}","share":60}],"notes":null}""",
      """{"kind":"fertilize","actions":[],"pesticides":[],"moisture":"wet","notes":null}"""
    )
    val malformedDate = s"""{"plantId":"${plantId.value}","date":"tomorrow","details":$careRequest}"""
    val invalidDates  = List(
      s"""{"plantId":"${plantId.value}","details":$careRequest}""",
      malformedDate,
      s"""{"plantId":"${plantId.value}","date":"2026-01-01T00:00","details":$careRequest}"""
    )
    val invalidBodies =
      invalidDates ++ invalidDetails.map(details => s"""{"plantId":"${plantId.value}","date":"$date","details":$details}""") :+
        s"""{"date":"$date","details":$careRequest}""" :+
        s"""{"plantId":"","date":"$date","details":$careRequest}"""
    val refs   = Refs()
    val server = buildOperationApi(refs)

    val responses = invalidBodies.map(body => sendPostRequest(path = "/operations", body, server).code)
    val malformed = sendPostRequest(path = "/operations", malformedDate, server)

    assertEquals(responses, List.fill(invalidBodies.size)(StatusCode.BadRequest))
    assert(malformed.body.merge.contains("Invalid value for: body"))
    assertEquals(refs.logOperationCalls.get(), Vector.empty)

  test("should hide storage failures returned by read operations"):
    val server = buildOperationApi(getOperationsResult = GetOperationsResult.ReadFailed(RuntimeException("offline")))

    val operationsResponse = sendGetOperationsRequest(server)

    val expected = StatusCode.InternalServerError -> parseJson("""{"message":"journal could not be read"}""")
    assertEquals(operationsResponse.code -> decodeJsonBody(operationsResponse), expected)

  test("should hide the cause when logging an operation fails"):
    val server   = buildOperationApi(logOperationResult = LogOperationResult.LoggingFailed(RuntimeException("offline")))
    val response = sendPostRequest(path = "/operations", loggedCareRequest, server)

    val expected = StatusCode.InternalServerError -> parseJson("""{"message":"operation could not be logged"}""")
    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should report when the operation to edit does not exist"):
    val response = sendPutRequest(path = s"/operations/${repotOperation.id.value}", careRequest, buildOperationApi())
    assertEquals(response.code -> decodeJsonBody(response), StatusCode.NotFound -> parseJson("""{"message":"operation not found"}"""))

  test("should reject changing an operation to another type"):
    val url      = s"/operations/${repotOperation.id.value}"
    val response = sendPutRequest(url, careRequest, buildOperationApi(editOperationResult = EditOperationResult.OperationTypeMismatch))

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.Conflict -> parseJson("""{"message":"operation type cannot be changed"}"""))

  test("should hide storage failures returned when editing"):
    val url    = s"/operations/${repotOperation.id.value}"
    val server = buildOperationApi(editOperationResult = EditOperationResult.EditFailed(RuntimeException("offline")))

    val response = sendPutRequest(url, careRequest, server)

    val expected = StatusCode.InternalServerError -> parseJson("""{"message":"operation could not be edited"}""")
    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should return 422 when logging or editing with unavailable catalog references"):
    val server = buildOperationApi(
      logOperationResult = LogOperationResult.InvalidReferences(InvalidOperationReferences.UnknownSubstrateComponents(Set.empty)),
      editOperationResult = EditOperationResult.InvalidReferences(InvalidOperationReferences.UnknownPesticides(Set.empty))
    )
    val logged   = sendPostRequest(path = "/operations", loggedCareRequest, server)
    val edited   = sendPutRequest(path = s"/operations/${careOperation.id.value}", careRequest, server)
    val expected = StatusCode.UnprocessableEntity -> parseJson("""{"message":"operation references unknown or archived catalog entries"}""")
    assertEquals(logged.code -> decodeJsonBody(logged), expected)
    assertEquals(edited.code -> decodeJsonBody(edited), expected)

  test("should delete an operation"):
    val refs   = Refs()
    val server = buildOperationApi(refs, deleteOperationResult = DeleteOperationResult.Deleted)

    val response = sendDeleteRequest(path = s"/operations/${careOperation.id.value}", server)

    assertEquals(response.code, StatusCode.NoContent)
    assertEquals(refs.deletedOperations.get(), Vector(careOperation.id))

  test("should report when the operation to delete does not exist"):
    val response = sendDeleteRequest(path = s"/operations/${repotOperation.id.value}", buildOperationApi())

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.NotFound -> parseJson("""{"message":"operation not found"}"""))

  test("should reject deleting a plant's current latest repot with a conflict"):
    val server = buildOperationApi(deleteOperationResult = DeleteOperationResult.CannotDeleteLatestRepot)

    val response = sendDeleteRequest(path = s"/operations/${repotOperation.id.value}", server)

    val expected = StatusCode.Conflict -> parseJson("""{"message":"cannot delete the plant's current latest repot"}""")
    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should hide storage failures returned when deleting"):
    val url      = s"/operations/${repotOperation.id.value}"
    val response = sendDeleteRequest(url, buildOperationApi(deleteOperationResult = DeleteOperationResult.DeleteFailed(RuntimeException("offline"))))

    val expected = StatusCode.InternalServerError -> parseJson("""{"message":"operation could not be deleted"}""")
    assertEquals(response.code -> decodeJsonBody(response), expected)

  private case class LogOperationCall(plantId: PlantId, date: Instant, details: OperationDetails)

  private case class Refs(
      requestedWindows: AtomicReference[Vector[OperationWindow]] = AtomicReference(Vector.empty),
      requestedDateRanges: AtomicReference[Vector[PlantId]] = AtomicReference(Vector.empty),
      logOperationCalls: AtomicReference[Vector[LogOperationCall]] = AtomicReference(Vector.empty),
      editedOperations: AtomicReference[Vector[(OperationId, OperationDetails)]] = AtomicReference(Vector.empty),
      deletedOperations: AtomicReference[Vector[OperationId]] = AtomicReference(Vector.empty)
  )

  private def buildOperationApi(
      refs: Refs = Refs(),
      getOperationsResult: GetOperationsResult = GetOperationsResult.Read(OperationPage(Vector.empty, hasNextPage = false)),
      operationDateRangeResult: GetOperationDateRangeResult = GetOperationDateRangeResult.Read(OperationDateRange.Empty),
      logOperationResult: LogOperationResult = LogOperationResult.Logged(OperationId("logged")),
      editOperationResult: EditOperationResult = EditOperationResult.OperationMissing,
      deleteOperationResult: DeleteOperationResult = DeleteOperationResult.OperationMissing
  ) =
    val operations = new OperationLedger:
      override def getOperations(plant: PlantId, window: OperationWindow): GetOperationsResult =
        refs.requestedWindows.updateAndGet(_ :+ window)
        getOperationsResult
      override def getOperationDateRange(plant: PlantId): GetOperationDateRangeResult =
        refs.requestedDateRanges.updateAndGet(_ :+ plant).pipe(_ => operationDateRangeResult)
      override def logOperation(plant: PlantId, date: Instant, details: OperationDetails): LogOperationResult =
        refs.logOperationCalls.updateAndGet(_ :+ LogOperationCall(plant, date, details)).pipe(_ => logOperationResult)
      override def editOperation(operation: OperationId, details: OperationDetails): EditOperationResult =
        refs.editedOperations.updateAndGet(_ :+ (operation -> details)).pipe(_ => editOperationResult)
      override def deleteOperation(operation: OperationId): DeleteOperationResult =
        refs.deletedOperations.updateAndGet(_ :+ operation).pipe(_ => deleteOperationResult)
    TapirStubInterpreter(SttpBackendStub.synchronous)
      .whenServerEndpointsRunLogic(OperationApi.serverEndpoints(using operations))
      .backend()

  private type TestServer = SttpBackend[Identity, Any]

  private def sendGetOperationsRequest(server: TestServer, offset: Int = 3, pageSize: Int = 10) =
    basicRequest.get(uri"http://test/operations?plantId=${plantId.value}&offset=$offset&pageSize=$pageSize").send(server)

  private def sendGetRequest(path: String, server: TestServer) =
    basicRequest.get(Uri.unsafeParse(s"http://test$path")).send(server)

  private def sendPostRequest(path: String, body: String, server: TestServer) =
    basicRequest.post(Uri.unsafeParse(s"http://test$path")).body(body).contentType("application/json").send(server)

  private def sendPutRequest(path: String, body: String, server: TestServer) =
    basicRequest.put(Uri.unsafeParse(s"http://test$path")).body(body).contentType("application/json").send(server)

  private def sendDeleteRequest(path: String, server: TestServer) =
    basicRequest.delete(Uri.unsafeParse(s"http://test$path")).send(server)

  private def decodeJsonBody(response: Response[Either[String, String]]) = parseJson(response.body.merge)
  private def parseJson(value: String)                                   = parse(value).fold(error => fail(error.message), identity)
