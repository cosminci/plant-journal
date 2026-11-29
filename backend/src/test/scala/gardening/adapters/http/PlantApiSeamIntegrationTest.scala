package gardening.adapters.http

import gardening.TestIds.buildUuid
import gardening.ports.PlantStore.{GetPlantsResult, ArchivedCountResult}
import gardening.usecases.PlantManager.{ArchivePlantResult, CreatePlantResult, EditPlantResult, GetDormancyHistoryResult, EditDormancyResult}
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
  private val substrate = Substrate.of(List(SubstratePart(perliteId, 100))).getOrElse(fail("invalid substrate"))
  private val plant     = Plant(
    PlantId("p1"),
    PlantDetails(Species("Ficus lyrata"), Nickname("Fern").some, Location("Balcony"), substrate, PlantStatus.Active),
    Instant.EPOCH
  )

  test("should create an active plant with its initial substrate and distinguish creation failures"):
    val body = s"""{"species":"Ficus lyrata","nickname":"Fern","location":"Balcony","substrate":[{"componentId":"${perliteId.value}","share":100}]}"""
    val createdRefs = Refs()

    val created = post(body, buildPlantApi(createdRefs))
    val unknown = post(body, buildPlantApi(createPlantResult = CreatePlantResult.UnknownComponent))
    val catalog = post(body, buildPlantApi(createPlantResult = CreatePlantResult.CatalogReadFailed(RuntimeException("secret"))))
    val failed  = post(body, buildPlantApi(createPlantResult = CreatePlantResult.CreateFailed(RuntimeException("secret"))))

    val expectedPlant = parseJson(
      s"""{"id":"p1","details":{"species":"Ficus lyrata","nickname":"Fern","location":"Balcony","substrate":[{"componentId":"${perliteId.value}","share":100}],"status":"active"},"registeredAt":"1970-01-01T00:00:00Z"}"""
    )
    assertEquals(created.code -> decodeJsonBody(created), StatusCode.Created             -> expectedPlant)
    val unknownComponentBody               = parseJson("""{"message":"unknown substrate component"}""")
    val catalogReadFailureBody             = parseJson("""{"message":"substrate catalog could not be read"}""")
    assertEquals(unknown.code -> decodeJsonBody(unknown), StatusCode.UnprocessableEntity -> unknownComponentBody)
    assertEquals(catalog.code -> decodeJsonBody(catalog), StatusCode.ServiceUnavailable  -> catalogReadFailureBody)
    assertEquals(failed.code  -> decodeJsonBody(failed), StatusCode.InternalServerError  -> parseJson("""{"message":"plant could not be created"}"""))
    assertEquals(createdRefs.createdDetails.get(), Vector(plant.details))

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
    val archived     = plant.copy(id = PlantId("archived"), details = plant.details.copy(status = PlantStatus.Archived))
    val activeRefs   = Refs()
    val archivedRefs = Refs()

    val activeResponse   = get("/plants", buildPlantApi(activeRefs, plantsResult = GetPlantsResult.Read(Vector(plant))))
    val archivedResponse = get("/plants?status=archived", buildPlantApi(archivedRefs, plantsResult = GetPlantsResult.Read(Vector(archived))))
    val invalidResponse  = get("/plants?status=unknown", buildPlantApi(activeRefs))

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
    assertEquals(invalidResponse.code, StatusCode.BadRequest)
    assertEquals(activeRefs.requestedStatuses.get(), Vector(PlantStatus.Active))
    assertEquals(archivedRefs.requestedStatuses.get(), Vector(PlantStatus.Archived))

  test("should return a read error when plant details cannot be loaded"):
    val response = get("/plants", buildPlantApi(plantsResult = GetPlantsResult.ReadFailed(RuntimeException("offline"))))

    assertEquals(response.code, StatusCode.InternalServerError)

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

  test("should archive a plant and distinguish missing, already archived, and failed writes"):
    val archivePath  = s"/plants/${plant.id.value}"
    val archivePatch = """[{"op":"replace","path":"/details/status","value":"archived"}]"""
    val refs         = Refs()

    val archived = patch(archivePath, archivePatch, buildPlantApi(refs))
    val missing  = patch(archivePath, archivePatch, buildPlantApi(refs, archivePlantResult = ArchivePlantResult.PlantMissing))
    val repeat   = patch(archivePath, archivePatch, buildPlantApi(refs, archivePlantResult = ArchivePlantResult.PlantArchived))
    val failed   =
      patch(archivePath, archivePatch, buildPlantApi(refs, archivePlantResult = ArchivePlantResult.ArchiveFailed(RuntimeException("secret"))))

    val expectedMissing = StatusCode.NotFound            -> parseJson("""{"message":"plant not found"}""")
    val expectedRepeat  = StatusCode.Conflict            -> parseJson("""{"message":"plant already archived"}""")
    val expectedFailed  = StatusCode.InternalServerError -> parseJson("""{"message":"plant could not be archived"}""")
    assertEquals(archived.code, StatusCode.NoContent)
    assertEquals(missing.code -> decodeJsonBody(missing), expectedMissing)
    assertEquals(repeat.code  -> decodeJsonBody(repeat), expectedRepeat)
    assertEquals(failed.code  -> decodeJsonBody(failed), expectedFailed)
    assertEquals(refs.archivedPlants.get(), Vector.fill(4)(plant.id))

  test("should reject unsupported plant patches without archiving"):
    val refs   = Refs()
    val server = buildPlantApi(refs)
    val path   = s"/plants/${plant.id.value}"

    val responses = List(
      """[{"op":"replace","path":"/details/status","value":"active"}]""",
      """[{"op":"replace","path":"/details/status","value":true}]""",
      """[{"op":"remove","path":"/details/status"}]""",
      """[{"op":"replace","path":"/details/location","value":"Kitchen"}]""",
      """[{"op":"replace","path":"/details/status","value":"archived"},{"op":"replace","path":"/details/location","value":"Kitchen"}]""",
      """{"status":"archived"}""",
      "[]",
      ""
    ).map(body => patch(path, body, server).code)

    assertEquals(responses, List.fill(8)(StatusCode.BadRequest))
    val unsupported = patch(path, """[{"op":"replace","path":"/details/status","value":"active"}]""", server)
    val malformed   = patch(path, """{"status":"archived"}""", server)
    assertEquals(decodeJsonBody(unsupported), parseJson("""{"message":"unsupported plant patch"}"""))
    assert(malformed.body.merge.contains("Invalid value for: body"))
    assertEquals(refs.archivedPlants.get(), Vector.empty)

  test("should edit an active plant's details and distinguish missing, not-active, and validation failures"):
    val editPath  = s"/plants/${plant.id.value}"
    val editPatch =
      s"""[{"op":"replace","path":"/details",""" +
        s""""value":{"species":"Monstera deliciosa","nickname":"Monty","location":"Living room",""" +
        s""""substrate":[{"componentId":"${perliteId.value}","share":100}]}}]"""
    val refs = Refs()

    val edited   = patch(editPath, editPatch, buildPlantApi(refs))
    val missing  = patch(editPath, editPatch, buildPlantApi(refs, editPlantResult = EditPlantResult.PlantMissing))
    val archived = patch(editPath, editPatch, buildPlantApi(refs, editPlantResult = EditPlantResult.PlantArchived))
    val unknown  = patch(editPath, editPatch, buildPlantApi(refs, editPlantResult = EditPlantResult.UnknownComponent))
    val catalog  = patch(editPath, editPatch, buildPlantApi(refs, editPlantResult = EditPlantResult.CatalogReadFailed(RuntimeException("secret"))))
    val failed   = patch(editPath, editPatch, buildPlantApi(refs, editPlantResult = EditPlantResult.EditFailed(RuntimeException("secret"))))

    val expectedMissing  = StatusCode.NotFound            -> parseJson("""{"message":"plant not found"}""")
    val expectedArchived = StatusCode.Conflict            -> parseJson("""{"message":"plant already archived"}""")
    val expectedUnknown  = StatusCode.UnprocessableEntity -> parseJson("""{"message":"unknown substrate component"}""")
    val expectedCatalog  = StatusCode.ServiceUnavailable  -> parseJson("""{"message":"substrate catalog could not be read"}""")
    val expectedFailed   = StatusCode.InternalServerError -> parseJson("""{"message":"plant could not be edited"}""")
    val expectedDetails  = PlantDetails(Species("Monstera deliciosa"), Nickname("Monty").some, Location("Living room"), substrate, PlantStatus.Active)
    assertEquals(edited.code, StatusCode.NoContent)
    assertEquals(missing.code  -> decodeJsonBody(missing), expectedMissing)
    assertEquals(archived.code -> decodeJsonBody(archived), expectedArchived)
    assertEquals(unknown.code  -> decodeJsonBody(unknown), expectedUnknown)
    assertEquals(catalog.code  -> decodeJsonBody(catalog), expectedCatalog)
    assertEquals(failed.code   -> decodeJsonBody(failed), expectedFailed)
    assertEquals(refs.editedDetails.get(), Vector.fill(6)(plant.id -> expectedDetails))

  test("should reject a plant edit patch whose value cannot be read as plant details"):
    val refs   = Refs()
    val server = buildPlantApi(refs)
    val path   = s"/plants/${plant.id.value}"

    val response = patch(path, """[{"op":"replace","path":"/details","value":{"species":""}}]""", server)

    assertEquals(response.code, StatusCode.BadRequest)
    assertEquals(decodeJsonBody(response), parseJson("""{"message":"unsupported plant patch"}"""))
    assertEquals(refs.editedDetails.get(), Vector.empty)

  test("should require the JSON Patch media type for plant updates"):
    val refs     = Refs()
    val response = basicRequest
      .patch(Uri.unsafeParse(s"http://test/plants/${plant.id.value}"))
      .body("""[{"op":"replace","path":"/details/status","value":"archived"}]""")
      .contentType("application/json")
      .send(buildPlantApi(refs))

    val expected = StatusCode.UnsupportedMediaType -> parseJson("""{"message":"unsupported patch media type"}""")
    assertEquals(response.code -> decodeJsonBody(response), expected)
    assertEquals(refs.archivedPlants.get(), Vector.empty)

  test("should preserve stable period IDs in dormancy responses"):
    val day    = LocalDate.of(2026, 1, 1)
    val period = DormancyPeriod(DormancyPeriodId("winter"), day, maybeEndedAt = None)
    val server = buildPlantApi(
      dormancyRead = GetDormancyHistoryResult.Read(Vector(period)),
      dormancyEdit = EditDormancyResult.Edited(Vector(period))
    )
    val path     = "/plants/p1/dormancy"
    val expected = parseJson(s"""{"periods":[{"id":"winter","startedAt":"$day","endedAt":null}]}""")
    assertEquals(decodeJsonBody(get(path, server)), expected)
    val bodies = List(
      """{"kind":"start"}""",
      """{"kind":"end"}""",
      s"""{"kind":"correctDates","periods":[{"id":"winter","startedAt":"$day","endedAt":null}]}"""
    )
    bodies.foreach(body => assertEquals(decodeJsonBody(patchDormancy(body, server)), expected))
    assertEquals(patchDormancy("""{"kind":"correctDates","periods":[]}""", server).code, StatusCode.UnprocessableEntity)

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

  test("should report an archived plant separately from invalid dormancy dates"):
    val server = buildPlantApi(dormancyEdit = EditDormancyResult.PlantArchived)

    val response = patchDormancy("""{"kind":"start"}""", server)

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.UnprocessableEntity -> parseJson("""{"message":"plant already archived"}"""))

  private def patchDormancy(body: String, server: TestServer) =
    basicRequest.patch(Uri.unsafeParse("http://test/plants/p1/dormancy")).body(body).contentType("application/json").send(server)

  private case class Refs(
      requestedStatuses: AtomicReference[Vector[PlantStatus]] = AtomicReference(Vector.empty),
      archivedPlants: AtomicReference[Vector[PlantId]] = AtomicReference(Vector.empty),
      createdDetails: AtomicReference[Vector[PlantDetails]] = AtomicReference(Vector.empty),
      editedDetails: AtomicReference[Vector[(PlantId, PlantDetails)]] = AtomicReference(Vector.empty)
  )

  private def buildPlantApi(
      refs: Refs = Refs(),
      createPlantResult: CreatePlantResult = CreatePlantResult.Created(plant),
      plantsResult: GetPlantsResult = GetPlantsResult.Read(Vector.empty),
      archivedCountResult: ArchivedCountResult = ArchivedCountResult.Counted(0L),
      editPlantResult: EditPlantResult = EditPlantResult.Edited(plant),
      archivePlantResult: ArchivePlantResult = ArchivePlantResult.Archived,
      dormancyRead: GetDormancyHistoryResult = GetDormancyHistoryResult.Read(Vector.empty),
      dormancyEdit: EditDormancyResult = EditDormancyResult.InvalidDates
  ) =
    val plants = new PlantManager:
      def getDormancyHistory(plant: PlantId): GetDormancyHistoryResult         = dormancyRead
      def editDormancy(plant: PlantId, edit: DormancyEdit): EditDormancyResult = dormancyEdit
      override def createPlant(species: Species, maybeNickname: Option[Nickname], location: Location, substrate: Substrate): CreatePlantResult =
        refs.createdDetails.updateAndGet(_ :+ PlantDetails(species, maybeNickname, location, substrate, PlantStatus.Active))
        createPlantResult
      override def getPlants(status: PlantStatus): GetPlantsResult =
        refs.requestedStatuses.updateAndGet(_ :+ status)
        plantsResult
      override def getArchivedCount: ArchivedCountResult = archivedCountResult
      override def editPlant(id: PlantId, species: Species, maybeNickname: Option[Nickname], location: Location, substrate: Substrate)
          : EditPlantResult =
        refs.editedDetails.updateAndGet(_ :+ (id -> PlantDetails(species, maybeNickname, location, substrate, PlantStatus.Active)))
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
