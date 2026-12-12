package gardening.adapters.http

import gardening.TestIds.buildUuid
import gardening.ports.PlantStore.{ListPlantsResult, CountArchivedPlantsResult}
import gardening.usecases.PlantManager.{ArchivePlantResult, CreatePlantResult, EditPlantResult, ReadDormancyHistoryResult, EditDormancyResult}
import cats.data.NonEmptyList
import cats.syntax.option.*
import gardening.domain.*
import gardening.usecases.PlantManager
import gardening.domain.plants.*
import io.circe.parser.parse
import io.github.iltotore.iron.autoRefine
import sttp.client3.testing.SttpBackendStub
import sttp.client3.{Response, SttpBackend, basicRequest}
import sttp.model.{StatusCode, Uri}
import sttp.shared.Identity
import sttp.tapir.server.stub.TapirStubInterpreter

import java.time.{Instant, LocalDate}
import java.util.concurrent.atomic.AtomicReference

class PlantApiSeamIntegrationTest extends munit.FunSuite:

  private val perliteId = SubstrateComponentId(buildUuid(3))

  test("should create an active plant with its initial substrate"):
    val substrate    = Substrate.of(List(SubstratePart(perliteId, 100))).getOrElse(fail("invalid substrate"))
    val details      = PlantDetails(Species("Ficus lyrata"), Nickname("Fern").some, Location("Balcony"), substrate, PlantStatus.Active)
    val createdPlant = Plant(PlantId("p1"), details, Instant.EPOCH)
    val body = s"""{"species":"Ficus lyrata","nickname":"Fern","location":"Balcony","substrate":[{"componentId":"${perliteId.value}","share":100}]}"""
    val refs = Refs()
    val createResult = CreatePlantResult.Created(createdPlant)
    val server       = buildPlantApi(refs, createResult = createResult)
    val response     = post(body, server)
    val expectedBody = parseJson(
      s"""{"id":"p1","details":{"species":"Ficus lyrata","nickname":"Fern","location":"Balcony","substrate":[{"componentId":"${perliteId.value}","share":100}],"status":"active"},"registeredAt":"1970-01-01T00:00:00Z"}"""
    )

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.Created -> expectedBody)
    assertEquals(refs.createdDetails.get(), Vector(details))

  test("should map plant creation failures to HTTP results"):
    val body = s"""{"species":"Ficus lyrata","nickname":"Fern","location":"Balcony","substrate":[{"componentId":"${perliteId.value}","share":100}]}"""
    val refs = Refs()
    val unknownComponentResult   = CreatePlantResult.UnknownComponent
    val catalogFailureResult     = CreatePlantResult.CatalogReadFailed(RuntimeException("secret"))
    val createFailureResult      = CreatePlantResult.CreateFailed(RuntimeException("secret"))
    val unknownComponentResponse = post(body, buildPlantApi(refs, createResult = unknownComponentResult))
    val catalogFailureResponse   = post(body, buildPlantApi(refs, createResult = catalogFailureResult))
    val createFailureResponse    = post(body, buildPlantApi(refs, createResult = createFailureResult))
    val expectedUnknown          = StatusCode.UnprocessableEntity -> parseJson("""{"message":"unknown substrate component"}""")
    val expectedCatalog          = StatusCode.ServiceUnavailable  -> parseJson("""{"message":"substrate catalog could not be read"}""")
    val expectedFailed           = StatusCode.InternalServerError -> parseJson("""{"message":"plant could not be created"}""")

    assertEquals(unknownComponentResponse.code -> decodeJsonBody(unknownComponentResponse), expectedUnknown)
    assertEquals(catalogFailureResponse.code   -> decodeJsonBody(catalogFailureResponse), expectedCatalog)
    assertEquals(createFailureResponse.code    -> decodeJsonBody(createFailureResponse), expectedFailed)

  test("should reject blank plant details"):
    val refs  = Refs()
    val valid = s"""{"species":"Ficus lyrata","nickname":null,"location":"Balcony","substrate":[{"componentId":"${perliteId.value}","share":100}]}"""
    val invalid = List(
      valid.replace("Ficus lyrata", " "),
      valid.replace("Balcony", " "),
      valid.replace("\"nickname\":null", "\"nickname\":\" \"")
    )

    val server    = buildPlantApi(refs)
    val responses = invalid.map(body => post(body, server))

    assertEquals(responses.map(_.code), List.fill(3)(StatusCode.BadRequest))
    assertEquals(refs.createdDetails.get(), Vector.empty)

  test("should list active plants by default and archived plants on request"):
    val substrate   = Substrate.of(List(SubstratePart(perliteId, 100))).getOrElse(fail("invalid substrate"))
    val activePlant = Plant(
      PlantId("p1"),
      PlantDetails(Species("Ficus lyrata"), Nickname("Fern").some, Location("Balcony"), substrate, PlantStatus.Active),
      Instant.EPOCH
    )
    val archivedPlant        = activePlant.copy(id = PlantId("archived"), details = activePlant.details.copy(status = PlantStatus.Archived))
    val refs                 = Refs()
    val activePlantsResult   = ListPlantsResult.Listed(Vector(activePlant))
    val archivedPlantsResult = ListPlantsResult.Listed(Vector(archivedPlant))
    val expectedActive       = parseJson(
      s"""[{"id":"p1","details":{"species":"Ficus lyrata","nickname":"Fern","location":"Balcony","substrate":[{"componentId":"${perliteId.value}","share":100}],"status":"active"},"registeredAt":"1970-01-01T00:00:00Z"}]"""
    )
    val expectedArchived = parseJson(
      s"""[{"id":"archived","details":{"species":"Ficus lyrata","nickname":"Fern","location":"Balcony","substrate":[{"componentId":"${perliteId.value}","share":100}],"status":"archived"},"registeredAt":"1970-01-01T00:00:00Z"}]"""
    )

    val activeResponse = get("/plants", buildPlantApi(refs, plantsResult = activePlantsResult))

    assertEquals(activeResponse.code, StatusCode.Ok)
    assertEquals(decodeJsonBody(activeResponse), expectedActive)
    assertEquals(refs.requestedStatuses.get(), Vector(PlantStatus.Active))

    val archivedResponse = get("/plants?status=archived", buildPlantApi(refs, plantsResult = archivedPlantsResult))

    assertEquals(archivedResponse.code, StatusCode.Ok)
    assertEquals(decodeJsonBody(archivedResponse), expectedArchived)
    assertEquals(refs.requestedStatuses.get(), Vector(PlantStatus.Active, PlantStatus.Archived))

  test("should reject an unknown plant status without reading plants"):
    val refs     = Refs()
    val response = get("/plants?status=unknown", buildPlantApi(refs))

    assertEquals(response.code, StatusCode.BadRequest)
    assertEquals(refs.requestedStatuses.get(), Vector.empty)

  test("should return a read error when plant details cannot be loaded"):
    val refs     = Refs()
    val response = get("/plants", buildPlantApi(refs, plantsResult = ListPlantsResult.ReadFailed(RuntimeException("offline"))))
    val expected = StatusCode.InternalServerError -> parseJson("""{"message":"plants could not be read"}""")

    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should read the archived count without loading archived plants"):
    val refs = Refs()

    val response = get("/plants/archived/count", buildPlantApi(refs, countArchivedResult = CountArchivedPlantsResult.Counted(3L)))

    val expected = StatusCode.Ok -> parseJson("""{"count":3}""")
    assertEquals(response.code -> decodeJsonBody(response), expected)
    assertEquals(refs.requestedStatuses.get(), Vector.empty)

  test("should surface archived-count read failure without guessing a count"):
    val refs                = Refs()
    val countArchivedResult = CountArchivedPlantsResult.ReadFailed(RuntimeException("offline"))
    val response            = get("/plants/archived/count", buildPlantApi(refs, countArchivedResult = countArchivedResult))

    val expected = StatusCode.InternalServerError -> parseJson("""{"message":"archived count could not be read"}""")
    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should archive an active plant"):
    val plantId       = PlantId("p1")
    val archivePath   = s"/plants/${plantId.value}"
    val archivePatch  = """[{"op":"replace","path":"/details/status","value":"archived"}]"""
    val refs          = Refs()
    val archiveResult = ArchivePlantResult.Archived
    val server        = buildPlantApi(refs, archiveResult = archiveResult)
    val response      = patch(archivePath, archivePatch, server)

    assertEquals(response.code, StatusCode.NoContent)
    assertEquals(refs.archivedPlants.get(), Vector(plantId))

  test("should map plant archive failures to HTTP results"):
    val plantId      = PlantId("p1")
    val archivePath  = s"/plants/${plantId.value}"
    val archivePatch = """[{"op":"replace","path":"/details/status","value":"archived"}]"""
    val refs         = Refs()
    val failedResult = ArchivePlantResult.ArchiveFailed(RuntimeException("secret"))
    val cases        = List(
      (outcome = ArchivePlantResult.PlantMissing, status = StatusCode.NotFound, body = """{"message":"plant not found"}"""),
      (outcome = ArchivePlantResult.PlantArchived, status = StatusCode.Conflict, body = """{"message":"plant already archived"}"""),
      (outcome = failedResult, status = StatusCode.InternalServerError, body = """{"message":"plant could not be archived"}""")
    )

    cases.foreach: row =>
      val callsBefore = refs.archivedPlants.get()
      val response    = patch(archivePath, archivePatch, buildPlantApi(refs, archiveResult = row.outcome))

      assertEquals(response.code -> decodeJsonBody(response), row.status -> parseJson(row.body))
      assertEquals(refs.archivedPlants.get(), callsBefore :+ plantId)

  test("should reject unsupported plant patches without archiving"):
    val plantId     = PlantId("p1")
    val refs        = Refs()
    val server      = buildPlantApi(refs)
    val path        = s"/plants/${plantId.value}"
    val unsupported = patch(path, """[{"op":"replace","path":"/details/status","value":"active"}]""", server)
    val malformed   = patch(path, """{"status":"archived"}""", server)

    val otherResponses = List(
      """[{"op":"replace","path":"/details/status","value":true}]""",
      """[{"op":"remove","path":"/details/status"}]""",
      """[{"op":"replace","path":"/details/location","value":"Kitchen"}]""",
      """[{"op":"replace","path":"/details/status","value":"archived"},{"op":"replace","path":"/details/location","value":"Kitchen"}]""",
      "[]",
      ""
    ).map(body => patch(path, body, server).code)

    assertEquals(unsupported.code, StatusCode.BadRequest)
    assertEquals(malformed.code, StatusCode.BadRequest)
    assertEquals(otherResponses, List.fill(6)(StatusCode.BadRequest))
    assertEquals(decodeJsonBody(unsupported), parseJson("""{"message":"unsupported plant patch"}"""))
    assert(malformed.body.merge.contains("Invalid value for: body"))
    assertEquals(refs.archivedPlants.get(), Vector.empty)

  test("should edit an active plant's details"):
    val plantId   = PlantId("p1")
    val substrate = Substrate.of(List(SubstratePart(perliteId, 100))).getOrElse(fail("invalid substrate"))
    val editPath  = s"/plants/${plantId.value}"
    val editPatch =
      s"""[{"op":"replace","path":"/details",""" +
        s""""value":{"species":"Monstera deliciosa","nickname":"Monty","location":"Living room",""" +
        s""""substrate":[{"componentId":"${perliteId.value}","share":100}]}}]"""
    val expectedDetails = PlantDetails(Species("Monstera deliciosa"), Nickname("Monty").some, Location("Living room"), substrate, PlantStatus.Active)
    val editedPlant     = Plant(plantId, expectedDetails, Instant.EPOCH)
    val refs            = Refs()
    val editResult      = EditPlantResult.Edited(editedPlant)
    val server          = buildPlantApi(refs, editResult = editResult)
    val response        = patch(editPath, editPatch, server)

    assertEquals(response.code, StatusCode.NoContent)
    assertEquals(refs.editedDetails.get(), Vector(EditPlantCall(plantId, expectedDetails)))

  test("should map plant edit failures to HTTP results"):
    val plantId   = PlantId("p1")
    val substrate = Substrate.of(List(SubstratePart(perliteId, 100))).getOrElse(fail("invalid substrate"))
    val editPath  = s"/plants/${plantId.value}"
    val editPatch =
      s"""[{"op":"replace","path":"/details",""" +
        s""""value":{"species":"Monstera deliciosa","nickname":"Monty","location":"Living room",""" +
        s""""substrate":[{"componentId":"${perliteId.value}","share":100}]}}]"""
    val expectedDetails = PlantDetails(Species("Monstera deliciosa"), Nickname("Monty").some, Location("Living room"), substrate, PlantStatus.Active)
    val expectedCall    = EditPlantCall(plantId, expectedDetails)
    val refs            = Refs()
    val catalogFailureResult = EditPlantResult.CatalogReadFailed(RuntimeException("secret"))
    val editFailureResult    = EditPlantResult.EditFailed(RuntimeException("secret"))
    val cases                = List(
      (outcome = EditPlantResult.PlantMissing, status = StatusCode.NotFound, body = """{"message":"plant not found"}"""),
      (outcome = EditPlantResult.PlantArchived, status = StatusCode.Conflict, body = """{"message":"plant already archived"}"""),
      (outcome = EditPlantResult.UnknownComponent, status = StatusCode.UnprocessableEntity, body = """{"message":"unknown substrate component"}"""),
      (outcome = catalogFailureResult, status = StatusCode.ServiceUnavailable, body = """{"message":"substrate catalog could not be read"}"""),
      (outcome = editFailureResult, status = StatusCode.InternalServerError, body = """{"message":"plant could not be edited"}""")
    )

    cases.foreach: row =>
      val callsBefore = refs.editedDetails.get()
      val response    = patch(editPath, editPatch, buildPlantApi(refs, editResult = row.outcome))

      assertEquals(response.code -> decodeJsonBody(response), row.status -> parseJson(row.body))
      assertEquals(refs.editedDetails.get(), callsBefore :+ expectedCall)

  test("should reject a plant edit patch whose value cannot be read as plant details"):
    val plantId = PlantId("p1")
    val refs    = Refs()
    val server  = buildPlantApi(refs)
    val path    = s"/plants/${plantId.value}"

    val response = patch(path, """[{"op":"replace","path":"/details","value":{"species":""}}]""", server)

    assertEquals(response.code, StatusCode.BadRequest)
    assertEquals(decodeJsonBody(response), parseJson("""{"message":"unsupported plant patch"}"""))
    assertEquals(refs.editedDetails.get(), Vector.empty)

  test("should require the JSON Patch media type for plant updates"):
    val plantId  = PlantId("p1")
    val refs     = Refs()
    val response = basicRequest
      .patch(Uri.unsafeParse(s"http://test/plants/${plantId.value}"))
      .body("""[{"op":"replace","path":"/details/status","value":"archived"}]""")
      .contentType("application/json")
      .send(buildPlantApi(refs))

    val expected = StatusCode.UnsupportedMediaType -> parseJson("""{"message":"unsupported patch media type"}""")
    assertEquals(response.code -> decodeJsonBody(response), expected)
    assertEquals(refs.archivedPlants.get(), Vector.empty)

  test("should map dormancy commands and preserve stable period IDs"):
    val day     = LocalDate.of(2026, 1, 1)
    val plantId = PlantId("p1")
    val period  = DormancyPeriod(DormancyPeriodId("winter"), day, maybeEndedAt = None)
    val refs    = Refs()
    val server  = buildPlantApi(
      refs,
      historyResult = ReadDormancyHistoryResult.Listed(Vector(period)),
      dormancyEdit = EditDormancyResult.Edited(Vector(period))
    )
    val path                      = s"/plants/${plantId.value}/dormancy"
    val expected                  = parseJson(s"""{"periods":[{"id":"winter","startedAt":"$day","endedAt":null}]}""")
    val readResponse              = get(path, server)
    val startBody                 = """{"kind":"start"}"""
    val endBody                   = """{"kind":"end"}"""
    val correctionBody            = s"""{"kind":"correctDates","periods":[{"id":"winter","startedAt":"$day","endedAt":null}]}"""
    val invalidCorrectionBody     = """{"kind":"correctDates","periods":[]}"""
    val startResponse             = patchDormancy(startBody, server)
    val endResponse               = patchDormancy(endBody, server)
    val correctionResponse        = patchDormancy(correctionBody, server)
    val invalidCorrectionResponse = patchDormancy(invalidCorrectionBody, server)
    val invalidCorrectionOutcome  = invalidCorrectionResponse.code -> decodeJsonBody(invalidCorrectionResponse)
    val expectedInvalidCorrection = StatusCode.UnprocessableEntity -> parseJson("""{"message":"invalid dormancy dates"}""")
    val expectedDormancyEdits     = Vector(
      DormancyEditCall(plantId, DormancyEdit.Start),
      DormancyEditCall(plantId, DormancyEdit.End),
      DormancyEditCall(plantId, DormancyEdit.CorrectDates(NonEmptyList.one(period)))
    )

    assertEquals(decodeJsonBody(readResponse), expected)
    assertEquals(decodeJsonBody(startResponse), expected)
    assertEquals(decodeJsonBody(endResponse), expected)
    assertEquals(decodeJsonBody(correctionResponse), expected)
    assertEquals(invalidCorrectionOutcome, expectedInvalidCorrection)
    assertEquals(refs.requestedDormancyHistory.get(), Vector(plantId))
    assertEquals(refs.dormancyEdits.get(), expectedDormancyEdits)

  test("should report dormancy read and edit failures"):
    val refs           = Refs()
    val offline        = RuntimeException("offline")
    val historyFailure = ReadDormancyHistoryResult.ReadFailed(offline)
    val editFailure    = EditDormancyResult.EditFailed(offline)
    val cases          = List(
      (history = ReadDormancyHistoryResult.PlantMissing, edit = EditDormancyResult.PlantMissing, status = StatusCode.NotFound),
      (history = historyFailure, edit = editFailure, status = StatusCode.InternalServerError)
    )
    cases.foreach: row =>
      val server = buildPlantApi(refs, historyResult = row.history, dormancyEdit = row.edit)
      assertEquals(get("/plants/p1/dormancy", server).code, row.status)
      assertEquals(patchDormancy("""{"kind":"start"}""", server).code, row.status)

  test("should reject dormancy edits for archived plants"):
    val refs   = Refs()
    val server = buildPlantApi(refs, dormancyEdit = EditDormancyResult.PlantArchived)

    val response = patchDormancy("""{"kind":"start"}""", server)

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.UnprocessableEntity -> parseJson("""{"message":"plant already archived"}"""))

  private def patchDormancy(body: String, server: TestServer) =
    basicRequest.patch(Uri.unsafeParse("http://test/plants/p1/dormancy")).body(body).contentType("application/json").send(server)

  private case class EditPlantCall(plantId: PlantId, details: PlantDetails)
  private case class DormancyEditCall(plantId: PlantId, edit: DormancyEdit)

  final private case class Refs(
      requestedStatuses: AtomicReference[Vector[PlantStatus]] = AtomicReference(Vector.empty),
      archivedPlants: AtomicReference[Vector[PlantId]] = AtomicReference(Vector.empty),
      createdDetails: AtomicReference[Vector[PlantDetails]] = AtomicReference(Vector.empty),
      editedDetails: AtomicReference[Vector[EditPlantCall]] = AtomicReference(Vector.empty),
      requestedDormancyHistory: AtomicReference[Vector[PlantId]] = AtomicReference(Vector.empty),
      dormancyEdits: AtomicReference[Vector[DormancyEditCall]] = AtomicReference(Vector.empty)
  )

  private def buildPlantApi(
      refs: Refs,
      createResult: CreatePlantResult = CreatePlantResult.CreateFailed(RuntimeException("not configured")),
      plantsResult: ListPlantsResult = ListPlantsResult.Listed(Vector.empty),
      countArchivedResult: CountArchivedPlantsResult = CountArchivedPlantsResult.Counted(0L),
      editResult: EditPlantResult = EditPlantResult.EditFailed(RuntimeException("not configured")),
      archiveResult: ArchivePlantResult = ArchivePlantResult.Archived,
      historyResult: ReadDormancyHistoryResult = ReadDormancyHistoryResult.Listed(Vector.empty),
      dormancyEdit: EditDormancyResult = EditDormancyResult.InvalidDates
  ) =
    val plants = new PlantManager:
      def readDormancyHistory(plant: PlantId): ReadDormancyHistoryResult =
        refs.requestedDormancyHistory.updateAndGet(_ :+ plant)
        historyResult
      def editDormancy(plant: PlantId, edit: DormancyEdit): EditDormancyResult =
        refs.dormancyEdits.updateAndGet(_ :+ DormancyEditCall(plant, edit))
        dormancyEdit
      override def create(species: Species, maybeNickname: Option[Nickname], location: Location, substrate: Substrate): CreatePlantResult =
        refs.createdDetails.updateAndGet(_ :+ PlantDetails(species, maybeNickname, location, substrate, PlantStatus.Active))
        createResult
      override def list(status: PlantStatus): ListPlantsResult =
        refs.requestedStatuses.updateAndGet(_ :+ status)
        plantsResult
      override def countArchived: CountArchivedPlantsResult = countArchivedResult
      override def edit(id: PlantId, species: Species, maybeNickname: Option[Nickname], location: Location, substrate: Substrate)
          : EditPlantResult =
        refs.editedDetails.updateAndGet(_ :+ EditPlantCall(id, PlantDetails(species, maybeNickname, location, substrate, PlantStatus.Active)))
        editResult
      override def archive(id: PlantId): ArchivePlantResult =
        refs.archivedPlants.updateAndGet(_ :+ id)
        archiveResult
    TapirStubInterpreter(SttpBackendStub.synchronous)
      .whenServerEndpointsRunLogic(PlantApi.serverEndpoints(using plants))
      .backend()

  private type TestServer = SttpBackend[Identity, Any]

  private def get(path: String, server: TestServer) =
    basicRequest.get(Uri.unsafeParse(s"http://test$path")).send(server)

  private def post(body: String, server: TestServer) =
    basicRequest.post(Uri.unsafeParse("http://test/plants")).body(body).contentType("application/json").send(server)

  private def patch(path: String, body: String, server: TestServer) =
    basicRequest.patch(Uri.unsafeParse(s"http://test$path")).body(body).contentType("application/json-patch+json").send(server)

  private def decodeJsonBody(response: Response[Either[String, String]]) = parseJson(response.body.merge)
  private def parseJson(value: String)                                   = parse(value).fold(error => fail(error.message), identity)
