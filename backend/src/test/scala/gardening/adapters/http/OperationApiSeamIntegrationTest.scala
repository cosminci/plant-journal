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

  private val plantId   = PlantId("p1")
  private val perliteId = SubstrateComponentId(buildUuid(3))

  test("should return the requested plant's care history"):
    val date           = Instant.parse("2026-01-01T00:00:00Z")
    val pesticideId    = PesticideId(buildUuid(32))
    val otherPesticide = PesticideId(buildUuid(31))
    val substrate      = Substrate.of(List(SubstratePart(perliteId, 100))).getOrElse(fail("invalid substrate"))
    val care           =
      OperationDetails.Care(Set(ActionType.Watered, ActionType.Pruned), Set(pesticideId, otherPesticide), MoistureLevel.Wet, Note("dry").some)
    val careOperation      = Operation(OperationId("care"), plantId, date, care)
    val repot              = OperationDetails.Repot(substrate, Note("fresh").some)
    val repotOperation     = Operation(OperationId("repot"), plantId, date.plusSeconds(1), repot)
    val refs               = Refs()
    val getOpResult        = GetOperationsResult.Read(OperationPage(Vector(careOperation, repotOperation), hasNextPage = true))
    val server             = buildOperationApi(refs, getOperationsResult = getOpResult)
    val operationsResponse = sendGetOperationsRequest(server)
    val expectedJson       =
      s"""{"operations":[{"id":"care","plantId":"p1","date":"$date","details":{"kind":"care","actions":["pruned","watered"],"pesticides":["${otherPesticide.value}","${pesticideId.value}"],"moisture":"wet","notes":"dry"}},{"id":"repot","plantId":"p1","date":"${date.plusSeconds(
          1
        )}","details":{"kind":"repot","substrate":[{"componentId":"${perliteId.value}","share":100}],"notes":"fresh"}}],"hasNextPage":true}"""

    assertEquals(operationsResponse.code -> decodeJsonBody(operationsResponse), StatusCode.Ok -> parseJson(expectedJson))
    assertEquals(refs.requestedWindows.get(), Vector(OperationWindow(offset = 3, size = 10)))

  test("should use the recent-operation window by default"):
    val refs      = Refs()
    val emptyPage = GetOperationsResult.Read(OperationPage(Vector.empty, hasNextPage = false))
    val server    = buildOperationApi(refs, getOperationsResult = emptyPage)
    val response  = sendGetRequest(path = s"/operations?plantId=${plantId.value}", server)

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.Ok -> parseJson("""{"operations":[],"hasNextPage":false}"""))
    assertEquals(refs.requestedWindows.get(), Vector(OperationWindow(offset = 0, size = 3)))

  test("should expose the entire recorded date range or an explicit empty history"):
    val date          = Instant.parse("2026-01-01T00:00:00Z")
    val lastDate      = date.plusSeconds(60)
    val rangePath     = s"/operations/date-range?plantId=${plantId.value}"
    val recordedRange = OperationDateRange.fromDates(List(date, lastDate))

    val refs           = Refs()
    val recordedServer = buildOperationApi(refs, operationDateRangeResult = GetOperationDateRangeResult.Read(recordedRange))

    val recordedResponse = sendGetRequest(rangePath, recordedServer)
    val emptyResult      = GetOperationDateRangeResult.Read(OperationDateRange.Empty)
    val emptyResponse    = sendGetRequest(rangePath, buildOperationApi(refs, operationDateRangeResult = emptyResult))

    val recordedJson     = s"""{"kind":"recorded","first":"$date","last":"$lastDate"}"""
    val expectedRecorded = StatusCode.Ok         -> parseJson(recordedJson)
    val actualRecorded   = recordedResponse.code -> decodeJsonBody(recordedResponse)
    val expectedEmpty    = StatusCode.Ok         -> parseJson("""{"kind":"empty"}""")
    val actualEmpty      = emptyResponse.code    -> decodeJsonBody(emptyResponse)
    assertEquals(actualRecorded, expectedRecorded)
    assertEquals(actualEmpty, expectedEmpty)
    assertEquals(refs.requestedDateRanges.get(), Vector(plantId, plantId))
    assertEquals(refs.requestedWindows.get(), Vector.empty)

  test("should log a care operation"):
    val date        = Instant.parse("2026-01-01T00:00:00Z")
    val care        = OperationDetails.Care(Set(ActionType.Watered, ActionType.Pruned), Set.empty, MoistureLevel.Wet, Note("dry").some)
    val requestBody =
      s"""{"plantId":"${plantId.value}","date":"$date","details":{"kind":"care","actions":["watered","pruned"],"pesticides":[],"moisture":"wet","notes":"dry"}}"""
    val loggedId = OperationId("logged")
    val refs     = Refs()
    val server   = buildOperationApi(refs, logOperationResult = LogOperationResult.Logged(loggedId))
    val response = sendPostRequest(path = "/operations", requestBody, server)
    val expected = StatusCode.Created -> parseJson(s"""{"id":"${loggedId.value}"}""")

    assertEquals(response.code -> decodeJsonBody(response), expected)
    assertEquals(refs.logOperationCalls.get(), Vector(LogOperationCall(plantId, date, care)))

  test("should replace the details of an existing repot"):
    val date  = Instant.parse("2026-01-01T00:00:01Z")
    val repot = OperationDetails.Repot(
      Substrate.of(List(SubstratePart(perliteId, 100))).getOrElse(fail("invalid substrate")),
      Note("fresh").some
    )
    val operationId = OperationId("repot")
    val operation   = Operation(operationId, plantId, date, repot)
    val requestBody = s"""{"kind":"repot","substrate":[{"componentId":"${perliteId.value}","share":100}],"notes":"fresh"}"""
    val refs        = Refs()
    val server      = buildOperationApi(refs, editOperationResult = EditOperationResult.Edited(operation))
    val response    = sendPutRequest(path = s"/operations/${operationId.value}", requestBody, server)
    val expected    = StatusCode.Ok -> parseJson(
      s"""{"id":"${operationId.value}","plantId":"${plantId.value}","date":"$date","details":{"kind":"repot","substrate":[{"componentId":"${perliteId.value}","share":100}],"notes":"fresh"}}"""
    )

    assertEquals(response.code -> decodeJsonBody(response), expected)
    assertEquals(refs.editedOperations.get(), Vector(EditOperationCall(operationId, repot)))

  test("should delete an operation"):
    val operationId = OperationId("care")
    val refs        = Refs()
    val server      = buildOperationApi(refs, deleteOperationResult = DeleteOperationResult.Deleted)
    val response    = sendDeleteRequest(path = s"/operations/${operationId.value}", server)

    assertEquals(response.code, StatusCode.NoContent)
    assertEquals(refs.deletedOperations.get(), Vector(operationId))

  test("should reject invalid operation windows"):
    val refs              = Refs()
    val emptyPage         = GetOperationsResult.Read(OperationPage(Vector.empty, hasNextPage = false))
    val server            = buildOperationApi(refs, getOperationsResult = emptyPage)
    val missingOffset     = sendGetRequest(path = "/operations?offset=0&pageSize=3", server)
    val emptyPlantId      = sendGetRequest(path = "/operations?plantId=", server)
    val negativeOffset    = sendGetOperationsRequest(server, offset = -1, pageSize = 3)
    val zeroPageSize      = sendGetOperationsRequest(server, offset = 0, pageSize = 0)
    val maximumPageSize   = sendGetOperationsRequest(server, offset = 0, pageSize = 10)
    val oversizedPageSize = sendGetOperationsRequest(server, offset = 0, pageSize = 11)

    assertEquals(missingOffset.code, StatusCode.BadRequest)
    assertEquals(emptyPlantId.code, StatusCode.BadRequest)
    assertEquals(negativeOffset.code, StatusCode.BadRequest)
    assertEquals(zeroPageSize.code, StatusCode.BadRequest)
    assertEquals(maximumPageSize.code, StatusCode.Ok)
    assertEquals(oversizedPageSize.code, StatusCode.BadRequest)
    assertEquals(refs.requestedWindows.get(), Vector(OperationWindow(offset = 0, size = 10)))

  test("should distinguish an unknown plant from a failed date-range read"):
    val rangePath     = s"/operations/date-range?plantId=${plantId.value}"
    val refs          = Refs()
    val missingServer = buildOperationApi(refs, operationDateRangeResult = GetOperationDateRangeResult.PlantMissing)
    val failedServer  = buildOperationApi(refs, operationDateRangeResult = GetOperationDateRangeResult.ReadFailed(RuntimeException("secret")))

    val missingResponse = sendGetRequest(rangePath, missingServer)
    val failedResponse  = sendGetRequest(rangePath, failedServer)

    val expectedMissing = StatusCode.NotFound            -> parseJson("""{"message":"plant not found"}""")
    val expectedFailed  = StatusCode.InternalServerError -> parseJson("""{"message":"operation dates could not be read"}""")
    val actualMissing   = missingResponse.code           -> decodeJsonBody(missingResponse)
    val actualFailed    = failedResponse.code            -> decodeJsonBody(failedResponse)
    assertEquals(actualMissing, expectedMissing)
    assertEquals(actualFailed, expectedFailed)
    assertEquals(refs.requestedDateRanges.get(), Vector(plantId, plantId))

  test("should expose invalid care actions as 422"):
    val requestBody =
      s"""{"plantId":"${plantId.value}","date":"2026-01-01T00:00:00Z","details":{"kind":"care","actions":["watered","pruned"],"pesticides":[],"moisture":"wet","notes":"dry"}}"""
    val refs   = Refs()
    val server = buildOperationApi(
      refs,
      logOperationResult = LogOperationResult.InvalidReferences(InvalidOperationReferences.InvalidCareActions)
    )
    val response = sendPostRequest(path = "/operations", requestBody, server)
    val expected = parseJson("""{"message":"pesticides require the pesticide action; noAction must be exclusive"}""")
    assertEquals(response.code -> decodeJsonBody(response), StatusCode.UnprocessableEntity -> expected)

  test("should reject new operations on archived plants with a conflict"):
    val requestBody =
      s"""{"plantId":"${plantId.value}","date":"2026-01-01T00:00:00Z","details":{"kind":"care","actions":["watered","pruned"],"pesticides":[],"moisture":"wet","notes":"dry"}}"""
    val refs   = Refs()
    val server = buildOperationApi(refs, logOperationResult = LogOperationResult.PlantArchived)

    val response = sendPostRequest(path = "/operations", requestBody, server)

    val expected = StatusCode.Conflict -> parseJson("""{"message":"plant already archived"}""")
    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should report when logging is attempted for an unknown plant"):
    val requestBody =
      s"""{"plantId":"${plantId.value}","date":"2026-01-01T00:00:00Z","details":{"kind":"care","actions":["watered","pruned"],"pesticides":[],"moisture":"wet","notes":"dry"}}"""
    val refs   = Refs()
    val server = buildOperationApi(refs, logOperationResult = LogOperationResult.PlantMissing)

    val response = sendPostRequest(path = "/operations", requestBody, server)

    val expected = StatusCode.NotFound -> parseJson("""{"message":"plant not found"}""")
    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should reject invalid or missing operation input without logging an operation"):
    val date                        = Instant.parse("2026-01-01T00:00:00Z")
    val careRequest                 = """{"kind":"care","actions":["watered","pruned"],"pesticides":[],"moisture":"wet","notes":"dry"}"""
    val unsupportedCareAction       = """{"kind":"care","actions":["misted"],"pesticides":[],"moisture":"wet","notes":null}"""
    val malformedPesticideId        = """{"kind":"care","actions":[],"pesticides":["not-a-uuid"],"moisture":"wet","notes":null}"""
    val emptySubstrate              = """{"kind":"repot","substrate":[],"notes":null}"""
    val zeroSubstrateShare          = s"""{"kind":"repot","substrate":[{"componentId":"${perliteId.value}","share":0}],"notes":null}"""
    val duplicateSubstrateComponent =
      s"""{"kind":"repot","substrate":[{"componentId":"${perliteId.value}","share":50},{"componentId":"${perliteId.value}","share":50}],"notes":null}"""
    val invalidSubstrateShares =
      s"""{"kind":"repot","substrate":[{"componentId":"${perliteId.value}","share":60},{"componentId":"${buildUuid(4)}","share":60}],"notes":null}"""
    val unsupportedOperationKind = """{"kind":"fertilize","actions":[],"pesticides":[],"moisture":"wet","notes":null}"""
    val invalidDetails           = List(
      unsupportedCareAction,
      malformedPesticideId,
      emptySubstrate,
      zeroSubstrateShare,
      duplicateSubstrateComponent,
      invalidSubstrateShares,
      unsupportedOperationKind
    )
    val malformedDate  = s"""{"plantId":"${plantId.value}","date":"tomorrow","details":$careRequest}"""
    val missingDate    = s"""{"plantId":"${plantId.value}","details":$careRequest}"""
    val partialDate    = s"""{"plantId":"${plantId.value}","date":"2026-01-01T00:00","details":$careRequest}"""
    val missingPlantId = s"""{"date":"$date","details":$careRequest}"""
    val emptyPlantId   = s"""{"plantId":"","date":"$date","details":$careRequest}"""
    val invalidDates   = List(missingDate, partialDate)
    val invalidBodies  =
      invalidDates ++ invalidDetails.map(details => s"""{"plantId":"${plantId.value}","date":"$date","details":$details}""") :+
        missingPlantId :+
        emptyPlantId
    val refs   = Refs()
    val server = buildOperationApi(refs)

    val responses = invalidBodies.map(body => sendPostRequest(path = "/operations", body, server).code)
    val malformed = sendPostRequest(path = "/operations", malformedDate, server)

    assertEquals(responses, List.fill(invalidBodies.size)(StatusCode.BadRequest))
    assertEquals(malformed.code, StatusCode.BadRequest)
    assert(malformed.body.merge.contains("Invalid value for: body"))
    assertEquals(refs.logOperationCalls.get(), Vector.empty)

  test("should hide storage failures returned by read operations"):
    val refs   = Refs()
    val server = buildOperationApi(refs, getOperationsResult = GetOperationsResult.ReadFailed(RuntimeException("offline")))

    val operationsResponse = sendGetOperationsRequest(server)

    val expected = StatusCode.InternalServerError -> parseJson("""{"message":"journal could not be read"}""")
    assertEquals(operationsResponse.code -> decodeJsonBody(operationsResponse), expected)

  test("should hide the cause when logging an operation fails"):
    val requestBody =
      s"""{"plantId":"${plantId.value}","date":"2026-01-01T00:00:00Z","details":{"kind":"care","actions":["watered","pruned"],"pesticides":[],"moisture":"wet","notes":"dry"}}"""
    val failure  = LogOperationResult.LoggingFailed(RuntimeException("offline"))
    val refs     = Refs()
    val server   = buildOperationApi(refs, logOperationResult = failure)
    val response = sendPostRequest(path = "/operations", requestBody, server)
    val expected = StatusCode.InternalServerError -> parseJson("""{"message":"operation could not be logged"}""")

    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should report when the operation to edit does not exist"):
    val operationId = OperationId("repot")
    val careRequest = """{"kind":"care","actions":["watered","pruned"],"pesticides":[],"moisture":"wet","notes":"dry"}"""
    val refs        = Refs()
    val server      = buildOperationApi(refs, editOperationResult = EditOperationResult.OperationMissing)
    val response    = sendPutRequest(path = s"/operations/${operationId.value}", careRequest, server)
    val expected    = StatusCode.NotFound -> parseJson("""{"message":"operation not found"}""")

    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should reject changing an operation to another type"):
    val operationId = OperationId("repot")
    val careRequest = """{"kind":"care","actions":["watered","pruned"],"pesticides":[],"moisture":"wet","notes":"dry"}"""
    val refs        = Refs()
    val server      = buildOperationApi(refs, editOperationResult = EditOperationResult.OperationTypeMismatch)
    val response    = sendPutRequest(s"/operations/${operationId.value}", careRequest, server)
    val expected    = StatusCode.Conflict -> parseJson("""{"message":"operation type cannot be changed"}""")

    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should hide storage failures returned when editing"):
    val operationId = OperationId("repot")
    val careRequest = """{"kind":"care","actions":["watered","pruned"],"pesticides":[],"moisture":"wet","notes":"dry"}"""
    val failure     = EditOperationResult.EditFailed(RuntimeException("offline"))
    val refs        = Refs()
    val server      = buildOperationApi(refs, editOperationResult = failure)
    val response    = sendPutRequest(s"/operations/${operationId.value}", careRequest, server)
    val expected    = StatusCode.InternalServerError -> parseJson("""{"message":"operation could not be edited"}""")

    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should return 422 when logging or editing with unavailable catalog references"):
    val date              = Instant.parse("2026-01-01T00:00:00Z")
    val care              = OperationDetails.Care(Set(ActionType.Watered, ActionType.Pruned), Set.empty, MoistureLevel.Wet, Note("dry").some)
    val loggedCareRequest =
      s"""{"plantId":"${plantId.value}","date":"$date","details":{"kind":"care","actions":["watered","pruned"],"pesticides":[],"moisture":"wet","notes":"dry"}}"""
    val careRequest = """{"kind":"care","actions":["watered","pruned"],"pesticides":[],"moisture":"wet","notes":"dry"}"""
    val operationId = OperationId("care")
    val refs        = Refs()
    val server      = buildOperationApi(
      refs,
      logOperationResult = LogOperationResult.InvalidReferences(InvalidOperationReferences.UnknownSubstrateComponents(Set.empty)),
      editOperationResult = EditOperationResult.InvalidReferences(InvalidOperationReferences.UnknownPesticides(Set.empty))
    )
    val logResponse  = sendPostRequest(path = "/operations", loggedCareRequest, server)
    val editResponse = sendPutRequest(path = s"/operations/${operationId.value}", careRequest, server)
    val expected     = StatusCode.UnprocessableEntity -> parseJson("""{"message":"operation references unknown or archived catalog entries"}""")

    assertEquals(logResponse.code  -> decodeJsonBody(logResponse), expected)
    assertEquals(editResponse.code -> decodeJsonBody(editResponse), expected)
    assertEquals(refs.logOperationCalls.get(), Vector(LogOperationCall(plantId, date, care)))
    assertEquals(refs.editedOperations.get(), Vector(EditOperationCall(operationId, care)))

  test("should report when the operation to delete does not exist"):
    val operationId = OperationId("repot")
    val refs        = Refs()
    val server      = buildOperationApi(refs, deleteOperationResult = DeleteOperationResult.OperationMissing)
    val response    = sendDeleteRequest(path = s"/operations/${operationId.value}", server)
    val expected    = StatusCode.NotFound -> parseJson("""{"message":"operation not found"}""")

    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should reject deleting a plant's current latest repot with a conflict"):
    val operationId = OperationId("repot")
    val refs        = Refs()
    val server      = buildOperationApi(refs, deleteOperationResult = DeleteOperationResult.CannotDeleteLatestRepot)
    val response    = sendDeleteRequest(path = s"/operations/${operationId.value}", server)
    val expected    = StatusCode.Conflict -> parseJson("""{"message":"cannot delete the plant's current latest repot"}""")

    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should hide storage failures returned when deleting"):
    val operationId = OperationId("repot")
    val failure     = DeleteOperationResult.DeleteFailed(RuntimeException("offline"))
    val refs        = Refs()
    val server      = buildOperationApi(refs, deleteOperationResult = failure)
    val response    = sendDeleteRequest(s"/operations/${operationId.value}", server)
    val expected    = StatusCode.InternalServerError -> parseJson("""{"message":"operation could not be deleted"}""")

    assertEquals(response.code -> decodeJsonBody(response), expected)

  private case class LogOperationCall(plantId: PlantId, date: Instant, details: OperationDetails)
  private case class EditOperationCall(operationId: OperationId, details: OperationDetails)

  private case class Refs(
      requestedWindows: AtomicReference[Vector[OperationWindow]] = AtomicReference(Vector.empty),
      requestedDateRanges: AtomicReference[Vector[PlantId]] = AtomicReference(Vector.empty),
      logOperationCalls: AtomicReference[Vector[LogOperationCall]] = AtomicReference(Vector.empty),
      editedOperations: AtomicReference[Vector[EditOperationCall]] = AtomicReference(Vector.empty),
      deletedOperations: AtomicReference[Vector[OperationId]] = AtomicReference(Vector.empty)
  )

  private def buildOperationApi(
      refs: Refs,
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
        refs.editedOperations.updateAndGet(_ :+ EditOperationCall(operation, details)).pipe(_ => editOperationResult)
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
