package gardening.adapters.http

import gardening.TestIds.buildUuid
import gardening.ports.SubstrateStore.{GetSubstrateComponentsResult, AddSubstrateComponentResult, GetSubstrateMixesResult, DeleteSubstrateMixResult}
import gardening.usecases.SubstrateCatalog.{ChangeSubstrateComponentResult, AddSubstrateMixResult, FindUnavailableComponentsResult}
import cats.syntax.option.*
import io.github.iltotore.iron.autoRefine
import gardening.domain.*
import gardening.usecases.SubstrateCatalog
import io.circe.parser.parse
import sttp.client3.testing.SttpBackendStub
import sttp.client3.{Response, SttpBackend, basicRequest}
import sttp.model.{StatusCode, Uri}
import sttp.shared.Identity
import sttp.tapir.server.stub.TapirStubInterpreter

import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.scalaUtilChainingOps

class SubstrateApiSeamIntegrationTest extends munit.FunSuite:

  test("should list substrate components at their resource path"):
    val componentId   = SubstrateComponentId(buildUuid(31))
    val componentData = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val component     = SubstrateComponent(componentId, componentData, SubstrateComponentStatus.Active)
    val expectedBody  = s"""[{"id":"${componentId.value}","data":{"name":"Pumice","info":"porous"},"status":"active"}]"""
    val refs          = Refs()
    val server        = buildSubstrateApi(refs, readResult = GetSubstrateComponentsResult.Read(Vector(component)))

    val listResponse   = sendGetRequest(path = "/substrates/components", server)
    val legacyResponse = sendGetRequest(path = "/substrate/components", server)

    assertResponse(listResponse, StatusCode.Ok, expectedBody)
    assertEquals(legacyResponse.code, StatusCode.NotFound)
    assertEquals(refs.addComponentCalls.get(), Vector.empty)

  test("should add a substrate component"):
    val componentId       = SubstrateComponentId(buildUuid(31))
    val componentData     = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val component         = SubstrateComponent(componentId, componentData, SubstrateComponentStatus.Active)
    val componentDataJson = """{"name":"Pumice","info":"porous"}"""
    val expectedBody      = s"""{"id":"${componentId.value}","data":$componentDataJson,"status":"active"}"""
    val refs              = Refs()
    val server            = buildSubstrateApi(refs, addResult = AddSubstrateComponentResult.Added(component))

    val addResponse = sendPostRequest(path = "/substrates/components", componentDataJson, server)

    assertResponse(addResponse, StatusCode.Created, expectedBody)
    assertEquals(refs.addComponentCalls.get(), Vector(componentData))

  test("should edit substrate components and reject invalid, missing, or archived identifiers"):
    val componentId       = SubstrateComponentId(buildUuid(31))
    val componentData     = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val component         = SubstrateComponent(componentId, componentData, SubstrateComponentStatus.Active)
    val componentDataJson = """{"name":"Pumice","info":"porous"}"""
    val expectedBody      = s"""{"id":"${componentId.value}","data":$componentDataJson,"status":"active"}"""
    val expectedCall      = EditComponentCall(componentId = componentId, data = componentData)
    val componentPath     = s"/substrates/components/${componentId.value}"
    val refs              = Refs()
    val server            = buildSubstrateApi(refs, editResult = ChangeSubstrateComponentResult.Updated(component))
    val missingServer     = buildSubstrateApi(refs, editResult = ChangeSubstrateComponentResult.ComponentMissing)
    val archivedServer    = buildSubstrateApi(refs, editResult = ChangeSubstrateComponentResult.ComponentArchived)

    val editResponse     = sendPutRequest(componentPath, componentDataJson, server)
    val invalidResponse  = sendPutRequest(path = "/substrates/components/not-a-uuid", componentDataJson, server)
    val missingResponse  = sendPutRequest(componentPath, componentDataJson, missingServer)
    val archivedResponse = sendPutRequest(componentPath, componentDataJson, archivedServer)

    assertResponse(editResponse, StatusCode.Ok, expectedBody)
    assertResponse(invalidResponse, StatusCode.BadRequest, body = """{"message":"invalid substrate component id"}""")
    assertResponse(missingResponse, StatusCode.NotFound, body = """{"message":"substrate component not found"}""")
    assertResponse(archivedResponse, StatusCode.Conflict, body = """{"message":"substrate component is archived"}""")
    assertEquals(refs.editComponentCalls.get(), Vector(expectedCall, expectedCall, expectedCall))

  test("should archive substrate components and reject unknown, already-archived, or invalid identifiers"):
    val componentId           = SubstrateComponentId(buildUuid(31))
    val componentData         = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val archivedComponent     = SubstrateComponent(componentId, componentData, SubstrateComponentStatus.Archived)
    val expectedBody          = s"""{"id":"${componentId.value}","data":{"name":"Pumice","info":"porous"},"status":"archived"}"""
    val archivePath           = s"/substrates/components/${componentId.value}/archive"
    val refs                  = Refs()
    val server                = buildSubstrateApi(refs, archiveResult = ChangeSubstrateComponentResult.Updated(archivedComponent))
    val missingServer         = buildSubstrateApi(refs, archiveResult = ChangeSubstrateComponentResult.ComponentMissing)
    val alreadyArchivedServer = buildSubstrateApi(refs, archiveResult = ChangeSubstrateComponentResult.ComponentArchived)

    val archiveResponse         = sendPostRequest(archivePath, body = "", server)
    val invalidResponse         = sendPostRequest(path = "/substrates/components/not-a-uuid/archive", body = "", server)
    val missingResponse         = sendPostRequest(archivePath, body = "", missingServer)
    val alreadyArchivedResponse = sendPostRequest(archivePath, body = "", alreadyArchivedServer)

    assertResponse(archiveResponse, StatusCode.Ok, expectedBody)
    assertResponse(invalidResponse, StatusCode.BadRequest, body = """{"message":"invalid substrate component id"}""")
    assertResponse(missingResponse, StatusCode.NotFound, body = """{"message":"substrate component not found"}""")
    assertResponse(alreadyArchivedResponse, StatusCode.Conflict, body = """{"message":"substrate component is already archived"}""")
    assertEquals(refs.archiveComponentCalls.get(), Vector(componentId, componentId, componentId))

  test("should list substrate mixes"):
    val componentId  = SubstrateComponentId(buildUuid(31))
    val mixId        = buildUuid(41)
    val substrate    = Substrate.of(List(SubstratePart(componentId, share = 100))).getOrElse(fail("invalid test substrate"))
    val mix          = SubstrateMix(mixId, SubstrateMixName("Cactus mix"), SubstrateMixNotes("Free-draining").some, substrate)
    val expectedBody =
      s"""[{"id":"$mixId","name":"Cactus mix","notes":"Free-draining","substrate":[{"componentId":"${componentId.value}","share":100}]}]"""
    val refs   = Refs()
    val server = buildSubstrateApi(refs, mixReadResult = GetSubstrateMixesResult.Read(Vector(mix)))

    val listResponse = sendGetRequest(path = "/substrates/mixes", server)

    assertResponse(listResponse, StatusCode.Ok, expectedBody)
    assertEquals(refs.deleteMixCalls.get(), Vector.empty)

  test("should save a substrate mix"):
    val componentId  = SubstrateComponentId(buildUuid(31))
    val mixId        = buildUuid(41)
    val substrate    = Substrate.of(List(SubstratePart(componentId, share = 100))).getOrElse(fail("invalid test substrate"))
    val mix          = SubstrateMix(mixId, SubstrateMixName("Cactus mix"), SubstrateMixNotes("Free-draining").some, substrate)
    val mixDataJson  = s"""{"name":"Cactus mix","notes":"Free-draining","substrate":[{"componentId":"${componentId.value}","share":100}]}"""
    val expectedBody =
      s"""{"id":"$mixId","name":"Cactus mix","notes":"Free-draining","substrate":[{"componentId":"${componentId.value}","share":100}]}"""
    val expectedCall = AddMixCall(name = mix.name, maybeNotes = mix.maybeNotes, substrate = substrate)
    val refs         = Refs()
    val server       = buildSubstrateApi(refs, mixAddResult = AddSubstrateMixResult.Added(mix))

    val addResponse = sendPostRequest(path = "/substrates/mixes", mixDataJson, server)

    assertResponse(addResponse, StatusCode.Created, expectedBody)
    assertEquals(refs.addMixCalls.get(), Vector(expectedCall))
    assertEquals(refs.deleteMixCalls.get(), Vector.empty)

  test("should permanently delete a substrate mix"):
    val mixId  = buildUuid(41)
    val refs   = Refs()
    val server = buildSubstrateApi(refs, mixDeleteResult = DeleteSubstrateMixResult.Deleted)

    val deleteResponse = sendDeleteRequest(path = s"/substrates/mixes/$mixId", server)

    assertEquals(deleteResponse.code, StatusCode.NoContent)
    assertEquals(refs.deleteMixCalls.get(), Vector(mixId))

  test("should reject saving a substrate mix with the same components and shares as an existing one"):
    val componentId  = SubstrateComponentId(buildUuid(31))
    val mixDataJson  = s"""{"name":"Cactus mix","notes":"Free-draining","substrate":[{"componentId":"${componentId.value}","share":100}]}"""
    val substrate    = Substrate.of(List(SubstratePart(componentId, share = 100))).getOrElse(fail("invalid test substrate"))
    val expectedCall = AddMixCall(
      name = SubstrateMixName("Cactus mix"),
      maybeNotes = SubstrateMixNotes("Free-draining").some,
      substrate = substrate
    )
    val refs   = Refs()
    val server = buildSubstrateApi(refs, mixAddResult = AddSubstrateMixResult.DuplicateSubstrate)

    val addResponse = sendPostRequest(path = "/substrates/mixes", mixDataJson, server)

    assertResponse(addResponse, StatusCode.Conflict, body = """{"message":"a substrate mix with these components already exists"}""")
    assertEquals(refs.addMixCalls.get(), Vector(expectedCall))

  test("should reject saving a substrate mix with an invalid substrate"):
    val refs   = Refs()
    val server = buildSubstrateApi(refs)

    val addResponse = sendPostRequest(path = "/substrates/mixes", body = """{"name":"Cactus mix","notes":null,"substrate":[]}""", server)

    assertEquals(addResponse.code, StatusCode.BadRequest)
    assertEquals(refs.addMixCalls.get(), Vector.empty)

  test("should reject deleting a substrate mix with an invalid identifier"):
    val refs   = Refs()
    val server = buildSubstrateApi(refs)

    val deleteResponse = sendDeleteRequest(path = "/substrates/mixes/not-a-uuid", server)

    assertResponse(deleteResponse, StatusCode.BadRequest, body = """{"message":"invalid substrate mix id"}""")
    assertEquals(refs.deleteMixCalls.get(), Vector.empty)

  test("should report component storage failures without exposing their details"):
    val componentId       = SubstrateComponentId(buildUuid(31))
    val componentData     = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val componentDataJson = """{"name":"Pumice","info":"porous"}"""
    val componentPath     = s"/substrates/components/${componentId.value}"
    val archivePath       = s"$componentPath/archive"
    val failure           = RuntimeException("private details")
    val refs              = Refs()
    val server            = buildSubstrateApi(
      refs,
      readResult = GetSubstrateComponentsResult.ReadFailed(failure),
      addResult = AddSubstrateComponentResult.AddFailed(failure),
      editResult = ChangeSubstrateComponentResult.UpdateFailed(failure),
      archiveResult = ChangeSubstrateComponentResult.UpdateFailed(failure)
    )

    val listResponse    = sendGetRequest(path = "/substrates/components", server)
    val addResponse     = sendPostRequest(path = "/substrates/components", componentDataJson, server)
    val editResponse    = sendPutRequest(componentPath, componentDataJson, server)
    val archiveResponse = sendPostRequest(archivePath, body = "", server)

    val readErrorBody    = """{"message":"substrate components could not be read"}"""
    val writeErrorBody   = """{"message":"substrate component could not be saved"}"""
    val archiveErrorBody = """{"message":"substrate component could not be archived"}"""
    assertResponse(listResponse, StatusCode.InternalServerError, readErrorBody)
    assertResponse(addResponse, StatusCode.InternalServerError, writeErrorBody)
    assertResponse(editResponse, StatusCode.InternalServerError, writeErrorBody)
    assertResponse(archiveResponse, StatusCode.InternalServerError, archiveErrorBody)
    assertEquals(refs.addComponentCalls.get(), Vector(componentData))
    assertEquals(refs.editComponentCalls.get(), Vector(EditComponentCall(componentId, componentData)))
    assertEquals(refs.archiveComponentCalls.get(), Vector(componentId))

  test("should report mix storage failures without exposing their details"):
    val componentId = SubstrateComponentId(buildUuid(31))
    val mixId       = buildUuid(41)
    val mixDataJson = s"""{"name":"Cactus mix","notes":"Free-draining","substrate":[{"componentId":"${componentId.value}","share":100}]}"""
    val substrate   = Substrate.of(List(SubstratePart(componentId, share = 100))).getOrElse(fail("invalid test substrate"))
    val expectedAdd = AddMixCall(
      name = SubstrateMixName("Cactus mix"),
      maybeNotes = SubstrateMixNotes("Free-draining").some,
      substrate = substrate
    )
    val failure = RuntimeException("private details")
    val refs    = Refs()
    val server  = buildSubstrateApi(
      refs,
      mixReadResult = GetSubstrateMixesResult.ReadFailed(failure),
      mixAddResult = AddSubstrateMixResult.AddFailed(failure),
      mixDeleteResult = DeleteSubstrateMixResult.DeleteFailed(failure)
    )

    val listResponse   = sendGetRequest(path = "/substrates/mixes", server)
    val addResponse    = sendPostRequest(path = "/substrates/mixes", mixDataJson, server)
    val deleteResponse = sendDeleteRequest(path = s"/substrates/mixes/$mixId", server)

    val readErrorBody   = """{"message":"substrate mixes could not be read"}"""
    val writeErrorBody  = """{"message":"substrate mix could not be saved"}"""
    val deleteErrorBody = """{"message":"substrate mix could not be deleted"}"""
    assertResponse(listResponse, StatusCode.InternalServerError, readErrorBody)
    assertResponse(addResponse, StatusCode.InternalServerError, writeErrorBody)
    assertResponse(deleteResponse, StatusCode.InternalServerError, deleteErrorBody)
    assertEquals(refs.addMixCalls.get(), Vector(expectedAdd))
    assertEquals(refs.deleteMixCalls.get(), Vector(mixId))

  private case class EditComponentCall(componentId: SubstrateComponentId, data: SubstrateComponentData)
  private case class AddMixCall(name: SubstrateMixName, maybeNotes: Option[SubstrateMixNotes], substrate: Substrate)

  final private case class Refs(
      addComponentCalls: AtomicReference[Vector[SubstrateComponentData]] = AtomicReference(Vector.empty),
      editComponentCalls: AtomicReference[Vector[EditComponentCall]] = AtomicReference(Vector.empty),
      archiveComponentCalls: AtomicReference[Vector[SubstrateComponentId]] = AtomicReference(Vector.empty),
      addMixCalls: AtomicReference[Vector[AddMixCall]] = AtomicReference(Vector.empty),
      deleteMixCalls: AtomicReference[Vector[UUID]] = AtomicReference(Vector.empty)
  )

  private def buildSubstrateApi(
      refs: Refs,
      readResult: GetSubstrateComponentsResult = GetSubstrateComponentsResult.ReadFailed(RuntimeException("unexpected component read")),
      addResult: AddSubstrateComponentResult = AddSubstrateComponentResult.AddFailed(RuntimeException("unexpected component add")),
      editResult: ChangeSubstrateComponentResult = ChangeSubstrateComponentResult.UpdateFailed(RuntimeException("unexpected component edit")),
      archiveResult: ChangeSubstrateComponentResult = ChangeSubstrateComponentResult.UpdateFailed(RuntimeException("unexpected component archive")),
      mixReadResult: GetSubstrateMixesResult = GetSubstrateMixesResult.ReadFailed(RuntimeException("unexpected mix read")),
      mixAddResult: AddSubstrateMixResult = AddSubstrateMixResult.AddFailed(RuntimeException("unexpected mix add")),
      mixDeleteResult: DeleteSubstrateMixResult = DeleteSubstrateMixResult.DeleteFailed(RuntimeException("unexpected mix delete"))
  ) =
    val catalog = new SubstrateCatalog:
      override def getSubstrateComponents: GetSubstrateComponentsResult                                            = readResult
      override def findUnavailableComponents(selected: Set[SubstrateComponentId]): FindUnavailableComponentsResult =
        fail("substrate endpoints must not check component availability")
      override def addSubstrateComponent(data: SubstrateComponentData): AddSubstrateComponentResult =
        refs.addComponentCalls.updateAndGet(_ :+ data).pipe(_ => addResult)
      override def editSubstrateComponent(id: SubstrateComponentId, data: SubstrateComponentData): ChangeSubstrateComponentResult =
        refs.editComponentCalls.updateAndGet(_ :+ EditComponentCall(componentId = id, data = data)).pipe(_ => editResult)
      override def archiveSubstrateComponent(id: SubstrateComponentId): ChangeSubstrateComponentResult =
        refs.archiveComponentCalls.updateAndGet(_ :+ id).pipe(_ => archiveResult)
      override def getSubstrateMixes: GetSubstrateMixesResult = mixReadResult
      override def addSubstrateMix(name: SubstrateMixName, maybeNotes: Option[SubstrateMixNotes], substrate: Substrate): AddSubstrateMixResult =
        refs.addMixCalls.updateAndGet(_ :+ AddMixCall(name = name, maybeNotes = maybeNotes, substrate = substrate)).pipe(_ => mixAddResult)
      override def deleteSubstrateMix(id: UUID): DeleteSubstrateMixResult =
        refs.deleteMixCalls.updateAndGet(_ :+ id).pipe(_ => mixDeleteResult)
    TapirStubInterpreter(SttpBackendStub.synchronous).whenServerEndpointsRunLogic(SubstrateApi.serverEndpoints(using catalog)).backend()

  private type TestServer = SttpBackend[Identity, Any]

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
  private def assertResponse(response: Response[Either[String, String]], status: StatusCode, body: String): Unit =
    assertEquals(response.code -> decodeJsonBody(response), status -> parseJson(body))
