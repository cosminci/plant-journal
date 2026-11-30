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

  private val componentId           = SubstrateComponentId(buildUuid(31))
  private val componentData         = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
  private val component             = SubstrateComponent(componentId, componentData, SubstrateComponentStatus.Active)
  private val archivedComponent     = component.copy(status = SubstrateComponentStatus.Archived)
  private val componentDataJson     = """{"name":"Pumice","info":"porous"}"""
  private val componentJson         = s"""{"id":"${componentId.value}","data":$componentDataJson,"status":"active"}"""
  private val archivedComponentJson = s"""{"id":"${componentId.value}","data":$componentDataJson,"status":"archived"}"""
  private val componentReadError    = """{"message":"substrate components could not be read"}"""
  private val componentWriteError   = """{"message":"substrate component could not be saved"}"""
  private val archiveFailedError    = """{"message":"substrate component could not be archived"}"""

  private val mixId       = buildUuid(41)
  private val substrate   = Substrate.of(List(SubstratePart(componentId, share = 100))).getOrElse(fail("invalid test substrate"))
  private val mix         = SubstrateMix(mixId, SubstrateMixName("Cactus mix"), SubstrateMixNotes("Free-draining").some, substrate)
  private val mixDataJson = s"""{"name":"Cactus mix","notes":"Free-draining","substrate":[{"componentId":"${componentId.value}","share":100}]}"""
  private val mixJson     =
    s"""{"id":"$mixId","name":"Cactus mix","notes":"Free-draining","substrate":[{"componentId":"${componentId.value}","share":100}]}"""
  private val mixReadError   = """{"message":"substrate mixes could not be read"}"""
  private val mixWriteError  = """{"message":"substrate mix could not be saved"}"""
  private val mixDeleteError = """{"message":"substrate mix could not be deleted"}"""

  test("should list and add substrate components at their resource path"):
    val refs   = Refs()
    val server = buildServer(refs)

    val listed = get("/substrates/components", server)
    val added  = post("/substrates/components", componentDataJson, server)
    val legacy = get("/substrate/components", server)

    assertResponse(listed, StatusCode.Ok, s"[$componentJson]")
    assertResponse(added, StatusCode.Created, componentJson)
    assertEquals(legacy.code, StatusCode.NotFound)
    assertEquals(refs.addedComponents.get(), Vector(componentData))

  test("should edit substrate components and reject invalid, missing, or archived identifiers"):
    val refs   = Refs()
    val server = buildServer(refs, editResult = ChangeSubstrateComponentResult.Updated(component))
    val url    = s"/substrates/components/${componentId.value}"

    val edited   = put(url, componentDataJson, server)
    val invalid  = put("/substrates/components/not-a-uuid", componentDataJson, server)
    val missing  = put(url, componentDataJson, buildServer())
    val archived = put(url, componentDataJson, buildServer(editResult = ChangeSubstrateComponentResult.ComponentArchived))

    assertResponse(edited, StatusCode.Ok, componentJson)
    assertResponse(invalid, StatusCode.BadRequest, """{"message":"invalid substrate component id"}""")
    assertResponse(missing, StatusCode.NotFound, """{"message":"substrate component not found"}""")
    assertResponse(archived, StatusCode.Conflict, """{"message":"substrate component is archived"}""")
    assertEquals(refs.editedComponents.get(), Vector(componentId -> componentData))

  test("should archive substrate components and reject unknown, already-archived, or invalid identifiers"):
    val refs   = Refs()
    val server = buildServer(refs, archiveResult = ChangeSubstrateComponentResult.Updated(archivedComponent))
    val url    = s"/substrates/components/${componentId.value}/archive"

    val archived        = post(url, body = "", server)
    val invalid         = post("/substrates/components/not-a-uuid/archive", body = "", server)
    val missing         = post(url, body = "", buildServer())
    val alreadyArchived = post(url, body = "", buildServer(archiveResult = ChangeSubstrateComponentResult.ComponentArchived))

    assertResponse(archived, StatusCode.Ok, archivedComponentJson)
    assertResponse(invalid, StatusCode.BadRequest, """{"message":"invalid substrate component id"}""")
    assertResponse(missing, StatusCode.NotFound, """{"message":"substrate component not found"}""")
    assertResponse(alreadyArchived, StatusCode.Conflict, """{"message":"substrate component is already archived"}""")
    assertEquals(refs.archivedComponents.get(), Vector(componentId))

  test("should hide substrate component catalog storage failures"):
    val failure = RuntimeException("private details")
    val server  = buildServer(
      readResult = GetSubstrateComponentsResult.ReadFailed(failure),
      addResult = AddSubstrateComponentResult.AddFailed(failure),
      editResult = ChangeSubstrateComponentResult.UpdateFailed(failure),
      archiveResult = ChangeSubstrateComponentResult.UpdateFailed(failure)
    )

    val listed   = get("/substrates/components", server)
    val added    = post("/substrates/components", componentDataJson, server)
    val edited   = put(s"/substrates/components/${componentId.value}", componentDataJson, server)
    val archived = post(s"/substrates/components/${componentId.value}/archive", body = "", server)

    assertResponse(listed, StatusCode.InternalServerError, componentReadError)
    assertResponse(added, StatusCode.InternalServerError, componentWriteError)
    assertResponse(edited, StatusCode.InternalServerError, componentWriteError)
    assertResponse(archived, StatusCode.InternalServerError, archiveFailedError)

  test("should list, save, and permanently delete substrate mixes at their shared resource path"):
    val refs   = Refs()
    val server = buildServer(refs, mixAddResult = AddSubstrateMixResult.Added(mix))

    val listed  = get("/substrates/mixes", server)
    val added   = post("/substrates/mixes", mixDataJson, server)
    val deleted = delete(s"/substrates/mixes/$mixId", server)

    assertResponse(listed, StatusCode.Ok, s"[$mixJson]")
    assertResponse(added, StatusCode.Created, mixJson)
    assertEquals(deleted.code, StatusCode.NoContent)
    assertEquals(refs.deletedMixes.get(), Vector(mixId))

  test("should reject saving a substrate mix with the same components and shares as an existing one"):
    val server = buildServer(mixAddResult = AddSubstrateMixResult.DuplicateSubstrate)

    val added = post("/substrates/mixes", mixDataJson, server)

    assertResponse(added, StatusCode.Conflict, """{"message":"a substrate mix with these components already exists"}""")

  test("should reject saving a substrate mix with an invalid substrate"):
    val server = buildServer()

    val added = post("/substrates/mixes", """{"name":"Cactus mix","notes":null,"substrate":[]}""", server)

    assertEquals(added.code, StatusCode.BadRequest)

  test("should reject deleting a substrate mix with an invalid identifier"):
    val server = buildServer()

    val deleted = delete("/substrates/mixes/not-a-uuid", server)

    assertResponse(deleted, StatusCode.BadRequest, """{"message":"invalid substrate mix id"}""")

  test("should hide substrate mix catalog storage failures"):
    val failure = RuntimeException("private details")
    val server  = buildServer(
      mixReadResult = GetSubstrateMixesResult.ReadFailed(failure),
      mixAddResult = AddSubstrateMixResult.AddFailed(failure),
      mixDeleteResult = DeleteSubstrateMixResult.DeleteFailed(failure)
    )

    val listed  = get("/substrates/mixes", server)
    val added   = post("/substrates/mixes", mixDataJson, server)
    val deleted = delete(s"/substrates/mixes/$mixId", server)

    assertResponse(listed, StatusCode.InternalServerError, mixReadError)
    assertResponse(added, StatusCode.InternalServerError, mixWriteError)
    assertResponse(deleted, StatusCode.InternalServerError, mixDeleteError)

  private case class Refs(
      addedComponents: AtomicReference[Vector[SubstrateComponentData]] = AtomicReference(Vector.empty),
      editedComponents: AtomicReference[Vector[(SubstrateComponentId, SubstrateComponentData)]] = AtomicReference(Vector.empty),
      archivedComponents: AtomicReference[Vector[SubstrateComponentId]] = AtomicReference(Vector.empty),
      deletedMixes: AtomicReference[Vector[UUID]] = AtomicReference(Vector.empty)
  )

  private def buildServer(
      refs: Refs = Refs(),
      readResult: GetSubstrateComponentsResult = GetSubstrateComponentsResult.Read(Vector(component)),
      addResult: AddSubstrateComponentResult = AddSubstrateComponentResult.Added(component),
      editResult: ChangeSubstrateComponentResult = ChangeSubstrateComponentResult.ComponentMissing,
      archiveResult: ChangeSubstrateComponentResult = ChangeSubstrateComponentResult.ComponentMissing,
      mixReadResult: GetSubstrateMixesResult = GetSubstrateMixesResult.Read(Vector(mix)),
      mixAddResult: AddSubstrateMixResult = AddSubstrateMixResult.Added(mix),
      mixDeleteResult: DeleteSubstrateMixResult = DeleteSubstrateMixResult.Deleted
  ) =
    val catalog = new SubstrateCatalog:
      override def getSubstrateComponents: GetSubstrateComponentsResult                                            = readResult
      override def findUnavailableComponents(selected: Set[SubstrateComponentId]): FindUnavailableComponentsResult =
        fail("substrate endpoints must not check component availability")
      override def addSubstrateComponent(data: SubstrateComponentData): AddSubstrateComponentResult =
        refs.addedComponents.updateAndGet(_ :+ data).pipe(_ => addResult)
      override def editSubstrateComponent(id: SubstrateComponentId, data: SubstrateComponentData): ChangeSubstrateComponentResult =
        refs.editedComponents.updateAndGet(_ :+ (id -> data)).pipe(_ => editResult)
      override def archiveSubstrateComponent(id: SubstrateComponentId): ChangeSubstrateComponentResult =
        refs.archivedComponents.updateAndGet(_ :+ id).pipe(_ => archiveResult)
      override def getSubstrateMixes: GetSubstrateMixesResult = mixReadResult
      override def addSubstrateMix(name: SubstrateMixName, maybeNotes: Option[SubstrateMixNotes], substrate: Substrate): AddSubstrateMixResult =
        mixAddResult
      override def deleteSubstrateMix(id: UUID): DeleteSubstrateMixResult =
        refs.deletedMixes.updateAndGet(_ :+ id).pipe(_ => mixDeleteResult)
    TapirStubInterpreter(SttpBackendStub.synchronous)
      .whenServerEndpointsRunLogic(SubstrateApi.serverEndpoints(using catalog))
      .backend()

  private type TestServer = SttpBackend[Identity, Any]

  private def get(path: String, server: TestServer) =
    basicRequest.get(Uri.unsafeParse(s"http://test$path")).send(server)

  private def post(path: String, body: String, server: TestServer) =
    basicRequest.post(Uri.unsafeParse(s"http://test$path")).body(body).contentType("application/json").send(server)

  private def put(path: String, body: String, server: TestServer) =
    basicRequest.put(Uri.unsafeParse(s"http://test$path")).body(body).contentType("application/json").send(server)

  private def delete(path: String, server: TestServer) =
    basicRequest.delete(Uri.unsafeParse(s"http://test$path")).send(server)

  private def decodeJsonBody(response: Response[Either[String, String]]) = parseJson(response.body.merge)
  private def parseJson(value: String)                                   = parse(value).fold(error => fail(error.message), identity)
  private def assertResponse(response: Response[Either[String, String]], status: StatusCode, body: String): Unit =
    assertEquals(response.code -> decodeJsonBody(response), status -> parseJson(body))
