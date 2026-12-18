package gardening.usecases

import cats.syntax.option.*
import gardening.capabilities.{IdGenerator, TestImplicits}
import gardening.domain.*
import gardening.ports.SubstrateStore.*
import gardening.ports.{SubstrateCatalogMetricsApi, SubstrateStore}
import gardening.usecases.SubstrateCatalog.{AddSubstrateMixResult, ChangeSubstrateComponentResult}
import gardening.usecases.SubstrateComponentReader.FindUnavailableComponentsResult
import io.github.iltotore.iron.autoRefine

import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.scalaUtilChainingOps

class SubstrateCatalogComponentTest extends munit.FunSuite with TestImplicits:

  test("should add an active substrate component with a generated identifier"):
    val data      = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val component = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val refs      = Refs()
    val catalog   = buildSubstrateCatalog(refs, components = ComponentReplies(add = AddSubstrateComponentResult.Added(component)))

    assertEquals(catalog.addSubstrateComponent(data), AddSubstrateComponentResult.Added(component))
    assertEquals(refs.addedComponents.get(), Vector(component))
    assertEquals(refs.updatedComponents.get(), Vector.empty)

  test("should list substrate components"):
    val data      = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val component = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val catalog   = buildSubstrateCatalog(components = ComponentReplies(read = GetSubstrateComponentsResult.Read(Vector(component))))

    assertEquals(catalog.getSubstrateComponents, GetSubstrateComponentsResult.Read(Vector(component)))

  test("should edit an active substrate component's data while preserving its status"):
    val withoutInfo = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val previous    = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val revised     = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("washed").some)
    val cases       = List((before = withoutInfo, after = previous), (before = previous, after = previous), (before = previous, after = revised))
    cases.foreach: scenario =>
      val refs     = Refs()
      val existing = SubstrateComponent(SubstrateComponentId(buildUuid(31)), scenario.before, SubstrateComponentStatus.Active)
      val edited   = existing.copy(data = scenario.after)
      val catalog  = buildSubstrateCatalog(refs, components = ComponentReplies(get = GetSubstrateComponentResult.Read(existing)))

      assertEquals(catalog.editSubstrateComponent(existing.id, scenario.after), ChangeSubstrateComponentResult.Updated(edited))
      assertEquals(refs.updatedComponents.get(), Vector(edited))

  test("should archive an active substrate component"):
    val data     = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val existing = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val archived = existing.copy(status = SubstrateComponentStatus.Archived)
    val refs     = Refs()
    val catalog  = buildSubstrateCatalog(refs, components = ComponentReplies(get = GetSubstrateComponentResult.Read(existing)))

    assertEquals(catalog.archiveSubstrateComponent(existing.id), ChangeSubstrateComponentResult.Updated(archived))
    assertEquals(refs.updatedComponents.get(), Vector(archived))

  test("should reject editing or archiving a missing substrate component without writing"):
    val id      = SubstrateComponentId(buildUuid(31))
    val data    = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs)

    assertEquals(catalog.editSubstrateComponent(id, data), ChangeSubstrateComponentResult.ComponentMissing)
    assertEquals(catalog.archiveSubstrateComponent(id), ChangeSubstrateComponentResult.ComponentMissing)
    assertEquals(refs.updatedComponents.get(), Vector.empty)

  test("should reject editing or re-archiving an already-archived substrate component without writing"):
    val data     = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val archived = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Archived)
    val refs     = Refs()
    val catalog  = buildSubstrateCatalog(refs, components = ComponentReplies(get = GetSubstrateComponentResult.Read(archived)))

    assertEquals(catalog.editSubstrateComponent(archived.id, data), ChangeSubstrateComponentResult.ComponentArchived)
    assertEquals(catalog.archiveSubstrateComponent(archived.id), ChangeSubstrateComponentResult.ComponentArchived)
    assertEquals(refs.updatedComponents.get(), Vector.empty)

  private val mixId     = buildUuid(41)
  private val substrate =
    Substrate.of(List(SubstratePart(SubstrateComponentId(buildUuid(31)), share = 100))).getOrElse(fail("invalid test substrate"))
  private val mixName       = SubstrateMixName("Cactus mix")
  private val maybeMixNotes = SubstrateMixNotes("Free-draining").some
  private val mix           = SubstrateMix(mixId, mixName, maybeMixNotes, substrate)

  test("should list saved substrate mixes"):
    val readResult = buildSubstrateCatalog(mixes = MixReplies(read = GetSubstrateMixesResult.Read(Vector(mix)))).getSubstrateMixes

    assertEquals(readResult, GetSubstrateMixesResult.Read(Vector(mix)))

  test("should assign an identifier when saving a substrate mix"):
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs, mixes = MixReplies(add = SaveSubstrateMixResult.Saved(mix)), nextId = mixId)

    val addResult = catalog.addSubstrateMix(mixName, maybeMixNotes, substrate)

    assertEquals(addResult, AddSubstrateMixResult.Added(mix))
    assertEquals(refs.addedMixes.get(), Vector(mix))

  test("should reject saving a substrate mix with the same components and shares as an existing one"):
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs, mixes = MixReplies(read = GetSubstrateMixesResult.Read(Vector(mix))))

    val addResult = catalog.addSubstrateMix(SubstrateMixName("Another name"), none, substrate)

    assertEquals(addResult, AddSubstrateMixResult.DuplicateSubstrate)
    assertEquals(refs.addedMixes.get(), Vector.empty)

  test("should permanently delete a saved substrate mix"):
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs)

    val deleteResult = catalog.deleteSubstrateMix(mixId)

    assertEquals(deleteResult, DeleteSubstrateMixResult.Deleted)
    assertEquals(refs.deletedMixes.get(), Vector(mixId))

  test("should preserve substrate component catalog failures"):
    val componentData = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val componentId   = SubstrateComponentId(buildUuid(31))
    val component     = SubstrateComponent(componentId, componentData, SubstrateComponentStatus.Active)
    val readFailure   = RuntimeException("storage unavailable")
    val writeFailure  = RuntimeException("write unavailable")
    val refs          = Refs()
    val components    = ComponentReplies(
      read = GetSubstrateComponentsResult.ReadFailed(readFailure),
      add = AddSubstrateComponentResult.AddFailed(readFailure),
      get = GetSubstrateComponentResult.ReadFailed(readFailure)
    )
    val writeFailures = ComponentReplies(
      get = GetSubstrateComponentResult.Read(component),
      update = UpdateSubstrateComponentResult.UpdateFailed(writeFailure)
    )
    val catalog             = buildSubstrateCatalog(refs, components = components)
    val writeFailingCatalog = buildSubstrateCatalog(refs, components = writeFailures)

    val readResult          = catalog.getSubstrateComponents
    val addResult           = catalog.addSubstrateComponent(componentData)
    val editResult          = catalog.editSubstrateComponent(componentId, componentData)
    val archiveResult       = catalog.archiveSubstrateComponent(componentId)
    val writeFailingEdit    = writeFailingCatalog.editSubstrateComponent(componentId, componentData)
    val writeFailingArchive = writeFailingCatalog.archiveSubstrateComponent(componentId)

    assertEquals(readResult, GetSubstrateComponentsResult.ReadFailed(readFailure))
    assertEquals(addResult, AddSubstrateComponentResult.AddFailed(readFailure))
    assertEquals(editResult, ChangeSubstrateComponentResult.UpdateFailed(readFailure))
    assertEquals(archiveResult, ChangeSubstrateComponentResult.UpdateFailed(readFailure))
    assertEquals(writeFailingEdit, ChangeSubstrateComponentResult.UpdateFailed(writeFailure))
    assertEquals(writeFailingArchive, ChangeSubstrateComponentResult.UpdateFailed(writeFailure))
    assertEquals(refs.addedComponents.get(), Vector(component))
    assertEquals(refs.updatedComponents.get(), Vector(component, component.copy(status = SubstrateComponentStatus.Archived)))

  test("should preserve substrate mix read and delete catalog failures"):
    val failure = RuntimeException("storage unavailable")
    val refs    = Refs()
    val catalog =
      buildSubstrateCatalog(
        refs,
        mixes = MixReplies(read = GetSubstrateMixesResult.ReadFailed(failure), delete = DeleteSubstrateMixResult.DeleteFailed(failure))
      )

    val readResult   = catalog.getSubstrateMixes
    val addResult    = catalog.addSubstrateMix(mixName, maybeMixNotes, substrate)
    val deleteResult = catalog.deleteSubstrateMix(mixId)

    assertEquals(readResult, GetSubstrateMixesResult.ReadFailed(failure))
    assertEquals(addResult, AddSubstrateMixResult.AddFailed(failure))
    assertEquals(deleteResult, DeleteSubstrateMixResult.DeleteFailed(failure))
    assertEquals(refs.addedMixes.get(), Vector.empty)
    assertEquals(refs.deletedMixes.get(), Vector(mixId))

  test("should preserve substrate mix write failures once the mix is known not to be a duplicate"):
    val failure = RuntimeException("storage unavailable")
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs, mixes = MixReplies(add = SaveSubstrateMixResult.SaveFailed(failure)), nextId = mixId)

    val addResult = catalog.addSubstrateMix(mixName, maybeMixNotes, substrate)

    assertEquals(addResult, AddSubstrateMixResult.AddFailed(failure))
    assertEquals(refs.addedMixes.get(), Vector(mix))

  test("should report unknown and archived selected components as unavailable"):
    val data      = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val component = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val archived  = SubstrateComponent(SubstrateComponentId(buildUuid(32)), data, SubstrateComponentStatus.Archived)
    val unknownId = SubstrateComponentId(buildUuid(33))
    val catalog   = buildSubstrateCatalog(components = ComponentReplies(read = GetSubstrateComponentsResult.Read(Vector(component, archived))))

    val result = catalog.findUnavailableComponents(Set(component.id, archived.id, unknownId))

    assertEquals(result, FindUnavailableComponentsResult.Checked(Set(archived.id, unknownId)))

  test("should preserve a catalog read failure when finding unavailable components"):
    val failure = RuntimeException("storage unavailable")
    val id      = SubstrateComponentId(buildUuid(31))
    val catalog = buildSubstrateCatalog(components = ComponentReplies(read = GetSubstrateComponentsResult.ReadFailed(failure)))

    assertEquals(catalog.findUnavailableComponents(Set(id)), FindUnavailableComponentsResult.ReadFailed(failure))

  final private case class Refs():
    val addedComponents   = AtomicReference(Vector.empty[SubstrateComponent])
    val updatedComponents = AtomicReference(Vector.empty[SubstrateComponent])
    val addedMixes        = AtomicReference(Vector.empty[SubstrateMix])
    val deletedMixes      = AtomicReference(Vector.empty[UUID])

  final private case class ComponentReplies(
      read: GetSubstrateComponentsResult = GetSubstrateComponentsResult.Read(Vector.empty),
      add: AddSubstrateComponentResult = AddSubstrateComponentResult.AddFailed(RuntimeException("unexpected add")),
      get: GetSubstrateComponentResult = GetSubstrateComponentResult.RecordMissing,
      update: UpdateSubstrateComponentResult = UpdateSubstrateComponentResult.Updated
  )

  final private case class MixReplies(
      read: GetSubstrateMixesResult = GetSubstrateMixesResult.Read(Vector.empty),
      add: SaveSubstrateMixResult = SaveSubstrateMixResult.SaveFailed(RuntimeException("unexpected save")),
      delete: DeleteSubstrateMixResult = DeleteSubstrateMixResult.Deleted
  )

  private def buildSubstrateCatalog(
      refs: Refs = Refs(),
      components: ComponentReplies = ComponentReplies(),
      mixes: MixReplies = MixReplies(),
      nextId: UUID = buildUuid(31)
  ) =
    val store = new SubstrateStore:
      override def getSubstrateComponents: GetSubstrateComponentsResult                          = components.read
      override def getSubstrateComponent(id: SubstrateComponentId): GetSubstrateComponentResult  = components.get
      override def addSubstrateComponent(value: SubstrateComponent): AddSubstrateComponentResult =
        refs.addedComponents.updateAndGet(_ :+ value).pipe(_ => components.add)
      override def updateSubstrateComponent(value: SubstrateComponent): UpdateSubstrateComponentResult =
        refs.updatedComponents.updateAndGet(_ :+ value).pipe(_ => components.update)
      override def getSubstrateMixes: GetSubstrateMixesResult                    = mixes.read
      override def saveSubstrateMix(value: SubstrateMix): SaveSubstrateMixResult =
        refs.addedMixes.updateAndGet(_ :+ value).pipe(_ => mixes.add)
      override def deleteSubstrateMix(id: UUID): DeleteSubstrateMixResult =
        refs.deletedMixes.updateAndGet(_ :+ id).pipe(_ => mixes.delete)
    given SubstrateCatalogMetricsApi with
      def setComponentDisplayNames(components: Vector[(SubstrateComponentId, String)]): Unit = ()
    SubstrateCatalog.make(using store, () => nextId)
