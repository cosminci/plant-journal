package gardening.adapters.http

import gardening.TestIds.buildUuid
import gardening.ports.PlantStore.{GetPlantsResult, ArchivedCountResult}
import gardening.usecases.PlantManager.{ArchivePlantResult, CreatePlantResult, EditPlantResult, GetDormancyHistoryResult, EditDormancyResult}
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
    val createdRefs  = Refs()
    val result       = CreatePlantResult.Created(createdPlant)
    val server       = buildPlantApi(createdRefs, createPlantResult = result)
    val response     = post(body, server)
    val expectedBody = parseJson(
      s"""{"id":"p1","details":{"species":"Ficus lyrata","nickname":"Fern","location":"Balcony","substrate":[{"componentId":"${perliteId.value}","share":100}],"status":"active"},"registeredAt":"1970-01-01T00:00:00Z"}"""
    )

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.Created -> expectedBody)
    assertEquals(createdRefs.createdDetails.get(), Vector(details))

  test("should map plant creation failures to HTTP results"):
    val body = s"""{"species":"Ficus lyrata","nickname":"Fern","location":"Balcony","substrate":[{"componentId":"${perliteId.value}","share":100}]}"""
    val unknownResult   = CreatePlantResult.UnknownComponent
    val catalogFailure  = CreatePlantResult.CatalogReadFailed(RuntimeException("secret"))
    val createFailure   = CreatePlantResult.CreateFailed(RuntimeException("secret"))
    val unknown         = post(body, buildPlantApi(createPlantResult = unknownResult))
    val catalog         = post(body, buildPlantApi(createPlantResult = catalogFailure))
    val failed          = post(body, buildPlantApi(createPlantResult = createFailure))
    val expectedUnknown = StatusCode.UnprocessableEntity -> parseJson("""{"message":"unknown substrate component"}""")
    val expectedCatalog = StatusCode.ServiceUnavailable  -> parseJson("""{"message":"substrate catalog could not be read"}""")
    val expectedFailed  = StatusCode.InternalServerError -> parseJson("""{"message":"plant could not be created"}""")

    assertEquals(unknown.code -> decodeJsonBody(unknown), expectedUnknown)
    assertEquals(catalog.code -> decodeJsonBody(catalog), expectedCatalog)
    assertEquals(failed.code  -> decodeJsonBody(failed), expectedFailed)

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
    val archivedPlant = activePlant.copy(id = PlantId("archived"), details = activePlant.details.copy(status = PlantStatus.Archived))
    val activeRefs    = Refs()
    val archivedRefs  = Refs()

    val activeResult     = GetPlantsResult.Read(Vector(activePlant))
    val archivedResult   = GetPlantsResult.Read(Vector(archivedPlant))
    val activeResponse   = get("/plants", buildPlantApi(activeRefs, plantsResult = activeResult))
    val archivedResponse = get("/plants?status=archived", buildPlantApi(archivedRefs, plantsResult = archivedResult))

    val expectedActive = parseJson(
      s"""[{"id":"p1","details":{"species":"Ficus lyrata","nickname":"Fern","location":"Balcony","substrate":[{"componentId":"${perliteId.value}","share":100}],"status":"active"},"registeredAt":"1970-01-01T00:00:00Z"}]"""
    )
    val expectedArchived = parseJson(
      s"""[{"id":"archived","details":{"species":"Ficus lyrata","nickname":"Fern","location":"Balcony","substrate":[{"componentId":"${perliteId.value}","share":100}],"status":"archived"},"registeredAt":"1970-01-01T00:00:00Z"}]"""
    )
    assertEquals(activeResponse.code, StatusCode.Ok)
    assertEquals(archivedResponse.code, StatusCode.Ok)
    assertEquals(decodeJsonBody(activeResponse), expectedActive)
    assertEquals(decodeJsonBody(archivedResponse), expectedArchived)
    assertEquals(activeRefs.requestedStatuses.get(), Vector(PlantStatus.Active))
    assertEquals(archivedRefs.requestedStatuses.get(), Vector(PlantStatus.Archived))

  test("should reject an unknown plant status without reading plants"):
    val refs     = Refs()
    val response = get("/plants?status=unknown", buildPlantApi(refs))

    assertEquals(response.code, StatusCode.BadRequest)
    assertEquals(refs.requestedStatuses.get(), Vector.empty)

  test("should return a read error when plant details cannot be loaded"):
    val response = get("/plants", buildPlantApi(plantsResult = GetPlantsResult.ReadFailed(RuntimeException("offline"))))
    val expected = StatusCode.InternalServerError -> parseJson("""{"message":"plants could not be read"}""")

    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should read the archived count without loading archived plants"):
    val refs = Refs()

    val response = get("/plants/archived/count", buildPlantApi(refs, archivedCountResult = ArchivedCountResult.Counted(3L)))

    val expected = StatusCode.Ok -> parseJson("""{"count":3}""")
    assertEquals(response.code -> decodeJsonBody(response), expected)
    assertEquals(refs.requestedStatuses.get(), Vector.empty)

  test("should surface archived-count read failure without guessing a count"):
    val response = get("/plants/archived/count", buildPlantApi(archivedCountResult = ArchivedCountResult.ReadFailed(RuntimeException("offline"))))

    val expected = StatusCode.InternalServerError -> parseJson("""{"message":"archived count could not be read"}""")
    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should archive an active plant"):
    val plantId      = PlantId("p1")
    val archivePath  = s"/plants/${plantId.value}"
    val archivePatch = """[{"op":"replace","path":"/details/status","value":"archived"}]"""
    val refs         = Refs()
    val result       = ArchivePlantResult.Archived
    val server       = buildPlantApi(refs, archivePlantResult = result)
    val response     = patch(archivePath, archivePatch, server)

    assertEquals(response.code, StatusCode.NoContent)
    assertEquals(refs.archivedPlants.get(), Vector(plantId))

  test("should map plant archive failures to HTTP results"):
    val plantId         = PlantId("p1")
    val archivePath     = s"/plants/${plantId.value}"
    val archivePatch    = """[{"op":"replace","path":"/details/status","value":"archived"}]"""
    val missingRefs     = Refs()
    val repeatRefs      = Refs()
    val failedRefs      = Refs()
    val missingResult   = ArchivePlantResult.PlantMissing
    val repeatResult    = ArchivePlantResult.PlantArchived
    val failedResult    = ArchivePlantResult.ArchiveFailed(RuntimeException("secret"))
    val missing         = patch(archivePath, archivePatch, buildPlantApi(missingRefs, archivePlantResult = missingResult))
    val repeat          = patch(archivePath, archivePatch, buildPlantApi(repeatRefs, archivePlantResult = repeatResult))
    val failed          = patch(archivePath, archivePatch, buildPlantApi(failedRefs, archivePlantResult = failedResult))
    val expectedMissing = StatusCode.NotFound            -> parseJson("""{"message":"plant not found"}""")
    val expectedRepeat  = StatusCode.Conflict            -> parseJson("""{"message":"plant already archived"}""")
    val expectedFailed  = StatusCode.InternalServerError -> parseJson("""{"message":"plant could not be archived"}""")

    assertEquals(missing.code -> decodeJsonBody(missing), expectedMissing)
    assertEquals(repeat.code  -> decodeJsonBody(repeat), expectedRepeat)
    assertEquals(failed.code  -> decodeJsonBody(failed), expectedFailed)
    assertEquals(missingRefs.archivedPlants.get(), Vector(plantId))
    assertEquals(repeatRefs.archivedPlants.get(), Vector(plantId))
    assertEquals(failedRefs.archivedPlants.get(), Vector(plantId))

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
    val result          = EditPlantResult.Edited(editedPlant)
    val server          = buildPlantApi(refs, editPlantResult = result)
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
    val missingRefs     = Refs()
    val archivedRefs    = Refs()
    val unknownRefs     = Refs()
    val catalogRefs     = Refs()
    val failedRefs      = Refs()
    val missing         = patch(editPath, editPatch, buildPlantApi(missingRefs, editPlantResult = EditPlantResult.PlantMissing))
    val archived        = patch(editPath, editPatch, buildPlantApi(archivedRefs, editPlantResult = EditPlantResult.PlantArchived))
    val unknown         = patch(editPath, editPatch, buildPlantApi(unknownRefs, editPlantResult = EditPlantResult.UnknownComponent))
    val catalog         = patch(
      editPath,
      editPatch,
      buildPlantApi(catalogRefs, editPlantResult = EditPlantResult.CatalogReadFailed(RuntimeException("secret")))
    )
    val failed = patch(editPath, editPatch, buildPlantApi(failedRefs, editPlantResult = EditPlantResult.EditFailed(RuntimeException("secret"))))
    val expectedMissing  = StatusCode.NotFound            -> parseJson("""{"message":"plant not found"}""")
    val expectedArchived = StatusCode.Conflict            -> parseJson("""{"message":"plant already archived"}""")
    val expectedUnknown  = StatusCode.UnprocessableEntity -> parseJson("""{"message":"unknown substrate component"}""")
    val expectedCatalog  = StatusCode.ServiceUnavailable  -> parseJson("""{"message":"substrate catalog could not be read"}""")
    val expectedFailed   = StatusCode.InternalServerError -> parseJson("""{"message":"plant could not be edited"}""")

    assertEquals(missing.code  -> decodeJsonBody(missing), expectedMissing)
    assertEquals(archived.code -> decodeJsonBody(archived), expectedArchived)
    assertEquals(unknown.code  -> decodeJsonBody(unknown), expectedUnknown)
    assertEquals(catalog.code  -> decodeJsonBody(catalog), expectedCatalog)
    assertEquals(failed.code   -> decodeJsonBody(failed), expectedFailed)
    assertEquals(missingRefs.editedDetails.get(), Vector(EditPlantCall(plantId, expectedDetails)))
    assertEquals(archivedRefs.editedDetails.get(), Vector(EditPlantCall(plantId, expectedDetails)))
    assertEquals(unknownRefs.editedDetails.get(), Vector(EditPlantCall(plantId, expectedDetails)))
    assertEquals(catalogRefs.editedDetails.get(), Vector(EditPlantCall(plantId, expectedDetails)))
    assertEquals(failedRefs.editedDetails.get(), Vector(EditPlantCall(plantId, expectedDetails)))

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
      dormancyRead = GetDormancyHistoryResult.Read(Vector(period)),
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
    val offline = RuntimeException("offline")
    val cases   = List(
      (read = GetDormancyHistoryResult.PlantMissing, edit = EditDormancyResult.PlantMissing, status = StatusCode.NotFound),
      (read = GetDormancyHistoryResult.ReadFailed(offline), edit = EditDormancyResult.EditFailed(offline), status = StatusCode.InternalServerError)
    )
    cases.foreach: row =>
      val server = buildPlantApi(dormancyRead = row.read, dormancyEdit = row.edit)
      assertEquals(get("/plants/p1/dormancy", server).code, row.status)
      assertEquals(patchDormancy("""{"kind":"start"}""", server).code, row.status)

  test("should reject dormancy edits for archived plants"):
    val server = buildPlantApi(dormancyEdit = EditDormancyResult.PlantArchived)

    val response = patchDormancy("""{"kind":"start"}""", server)

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.UnprocessableEntity -> parseJson("""{"message":"plant already archived"}"""))

  private def patchDormancy(body: String, server: TestServer) =
    basicRequest.patch(Uri.unsafeParse("http://test/plants/p1/dormancy")).body(body).contentType("application/json").send(server)

  private case class EditPlantCall(plantId: PlantId, details: PlantDetails)
  private case class DormancyEditCall(plantId: PlantId, edit: DormancyEdit)

  private case class Refs(
      requestedStatuses: AtomicReference[Vector[PlantStatus]] = AtomicReference(Vector.empty),
      archivedPlants: AtomicReference[Vector[PlantId]] = AtomicReference(Vector.empty),
      createdDetails: AtomicReference[Vector[PlantDetails]] = AtomicReference(Vector.empty),
      editedDetails: AtomicReference[Vector[EditPlantCall]] = AtomicReference(Vector.empty),
      requestedDormancyHistory: AtomicReference[Vector[PlantId]] = AtomicReference(Vector.empty),
      dormancyEdits: AtomicReference[Vector[DormancyEditCall]] = AtomicReference(Vector.empty)
  )

  private def buildPlantApi(
      refs: Refs = Refs(),
      createPlantResult: CreatePlantResult = CreatePlantResult.CreateFailed(RuntimeException("not configured")),
      plantsResult: GetPlantsResult = GetPlantsResult.Read(Vector.empty),
      archivedCountResult: ArchivedCountResult = ArchivedCountResult.Counted(0L),
      editPlantResult: EditPlantResult = EditPlantResult.EditFailed(RuntimeException("not configured")),
      archivePlantResult: ArchivePlantResult = ArchivePlantResult.Archived,
      dormancyRead: GetDormancyHistoryResult = GetDormancyHistoryResult.Read(Vector.empty),
      dormancyEdit: EditDormancyResult = EditDormancyResult.InvalidDates
  ) =
    val plants = new PlantManager:
      def getDormancyHistory(plant: PlantId): GetDormancyHistoryResult =
        refs.requestedDormancyHistory.updateAndGet(_ :+ plant)
        dormancyRead
      def editDormancy(plant: PlantId, edit: DormancyEdit): EditDormancyResult =
        refs.dormancyEdits.updateAndGet(_ :+ DormancyEditCall(plant, edit))
        dormancyEdit
      override def createPlant(species: Species, maybeNickname: Option[Nickname], location: Location, substrate: Substrate): CreatePlantResult =
        refs.createdDetails.updateAndGet(_ :+ PlantDetails(species, maybeNickname, location, substrate, PlantStatus.Active))
        createPlantResult
      override def getPlants(status: PlantStatus): GetPlantsResult =
        refs.requestedStatuses.updateAndGet(_ :+ status)
        plantsResult
      override def getArchivedCount: ArchivedCountResult = archivedCountResult
      override def editPlant(id: PlantId, species: Species, maybeNickname: Option[Nickname], location: Location, substrate: Substrate)
          : EditPlantResult =
        refs.editedDetails.updateAndGet(_ :+ EditPlantCall(id, PlantDetails(species, maybeNickname, location, substrate, PlantStatus.Active)))
        editPlantResult
      override def archivePlant(id: PlantId): ArchivePlantResult =
        refs.archivedPlants.updateAndGet(_ :+ id)
        archivePlantResult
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
