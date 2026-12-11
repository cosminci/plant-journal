package gardening.usecases

import gardening.ports.SubstrateStore.{GetSubstrateComponentsResult, AddSubstrateComponentResult, GetSubstrateComponentResult, UpdateSubstrateComponentResult, GetSubstrateMixesResult, SaveSubstrateMixResult, DeleteSubstrateMixResult}
import gardening.usecases.SubstrateCatalog.{ChangeSubstrateComponentResult, AddSubstrateMixResult, FindUnavailableComponentsResult}
import cats.syntax.option.*
import io.github.iltotore.iron.autoRefine
import gardening.domain.*
import gardening.ports.{SubstrateStore, SubstrateCatalogMetricsApi}
import gardening.capabilities.{IdGenerator, TestImplicits}

import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.scalaUtilChainingOps

class SubstrateCatalogComponentTest extends munit.FunSuite with TestImplicits:

  test("should add an active substrate component with a generated identifier"):
    val data      = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val component = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val refs      = Refs()
    val catalog   = buildSubstrateCatalog(refs, addResult = AddSubstrateComponentResult.Added(component))

    assertEquals(catalog.addSubstrateComponent(data), AddSubstrateComponentResult.Added(component))
    assertEquals(refs.addedComponents.get(), Vector(component))
    assertEquals(refs.updatedComponents.get(), Vector.empty)

  test("should list substrate components and publish their display names"):
    val data      = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val component = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val refs      = Refs()
    val catalog   = buildSubstrateCatalog(refs, readResult = GetSubstrateComponentsResult.Read(Vector(component)))

    assertEquals(catalog.getSubstrateComponents, GetSubstrateComponentsResult.Read(Vector(component)))
    assertEquals(refs.displayNameWrites.get(), Vector(Vector(component.id -> "Pumice")))
    assertEquals(refs.updatedComponents.get(), Vector.empty)

  test("should edit an active substrate component's data while preserving its status"):
    val withoutInfo = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val previous    = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val revised     = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("washed").some)
    val cases       = List((before = withoutInfo, after = previous), (before = previous, after = previous), (before = previous, after = revised))
    val refs        = Refs()

    cases.foreach: scenario =>
      val callsBefore = refs.updatedComponents.get()
      val existing    = SubstrateComponent(SubstrateComponentId(buildUuid(31)), scenario.before, SubstrateComponentStatus.Active)
      val edited      = existing.copy(data = scenario.after)
      val catalog     = buildSubstrateCatalog(refs, getResult = GetSubstrateComponentResult.Read(existing))

      assertEquals(catalog.editSubstrateComponent(existing.id, scenario.after), ChangeSubstrateComponentResult.Updated(edited))
      assertEquals(refs.updatedComponents.get(), callsBefore :+ edited)

  test("should archive an active substrate component"):
    val data     = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val existing = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val archived = existing.copy(status = SubstrateComponentStatus.Archived)
    val refs     = Refs()
    val catalog  = buildSubstrateCatalog(refs, getResult = GetSubstrateComponentResult.Read(existing))

    assertEquals(catalog.archiveSubstrateComponent(existing.id), ChangeSubstrateComponentResult.Updated(archived))
    assertEquals(refs.updatedComponents.get(), Vector(archived))

  test("should reject editing or archiving a missing substrate component without writing"):
    val id      = SubstrateComponentId(buildUuid(31))
    val data    = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs, getResult = GetSubstrateComponentResult.RecordMissing)

    assertEquals(catalog.editSubstrateComponent(id, data), ChangeSubstrateComponentResult.ComponentMissing)
    assertEquals(catalog.archiveSubstrateComponent(id), ChangeSubstrateComponentResult.ComponentMissing)
    assertEquals(refs.updatedComponents.get(), Vector.empty)

  test("should reject editing or re-archiving an already-archived substrate component without writing"):
    val data     = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val archived = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Archived)
    val refs     = Refs()
    val catalog  = buildSubstrateCatalog(refs, getResult = GetSubstrateComponentResult.Read(archived))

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
    val refs       = Refs()
    val readResult = buildSubstrateCatalog(refs, mixReadResult = GetSubstrateMixesResult.Read(Vector(mix))).getSubstrateMixes

    assertEquals(readResult, GetSubstrateMixesResult.Read(Vector(mix)))

  test("should assign an identifier when saving a substrate mix"):
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs, mixAddResult = SaveSubstrateMixResult.Saved(mix), nextId = () => mixId)

    val addResult = catalog.addSubstrateMix(mixName, maybeMixNotes, substrate)

    assertEquals(addResult, AddSubstrateMixResult.Added(mix))
    assertEquals(refs.addedMixes.get(), Vector(mix))

  test("should reject saving a substrate mix with the same components and shares as an existing one"):
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs, mixReadResult = GetSubstrateMixesResult.Read(Vector(mix)))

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
    val catalog       = buildSubstrateCatalog(
      refs,
      readResult = GetSubstrateComponentsResult.ReadFailed(readFailure),
      addResult = AddSubstrateComponentResult.AddFailed(readFailure),
      getResult = GetSubstrateComponentResult.ReadFailed(readFailure),
      nextId = () => componentId.value
    )
    val writeFailingCatalog =
      buildSubstrateCatalog(
        refs,
        getResult = GetSubstrateComponentResult.Read(component),
        updateResult = UpdateSubstrateComponentResult.UpdateFailed(writeFailure)
      )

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
        mixReadResult = GetSubstrateMixesResult.ReadFailed(failure),
        mixDeleteResult = DeleteSubstrateMixResult.DeleteFailed(failure)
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
    val catalog = buildSubstrateCatalog(refs, mixAddResult = SaveSubstrateMixResult.SaveFailed(failure), nextId = () => mixId)

    val addResult = catalog.addSubstrateMix(mixName, maybeMixNotes, substrate)

    assertEquals(addResult, AddSubstrateMixResult.AddFailed(failure))
    assertEquals(refs.addedMixes.get(), Vector(mix))

  test("should leave display names untouched when the startup read fails"):
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs, readResult = GetSubstrateComponentsResult.ReadFailed(RuntimeException("read failed")))

    val _ = catalog.getSubstrateComponents

    assertEquals(refs.displayNameWrites.get(), Vector.empty)

  test("should report unknown and archived selected components as unavailable without publishing display names"):
    val data      = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val component = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val archived  = SubstrateComponent(SubstrateComponentId(buildUuid(32)), data, SubstrateComponentStatus.Archived)
    val unknownId = SubstrateComponentId(buildUuid(33))
    val refs      = Refs()
    val catalog   = buildSubstrateCatalog(refs, readResult = GetSubstrateComponentsResult.Read(Vector(component, archived)))

    val result = catalog.findUnavailableComponents(Set(component.id, archived.id, unknownId))

    assertEquals(result, FindUnavailableComponentsResult.Checked(Set(archived.id, unknownId)))
    assertEquals(refs.displayNameWrites.get(), Vector.empty)

  test("should preserve a catalog read failure when finding unavailable components"):
    val failure = RuntimeException("storage unavailable")
    val id      = SubstrateComponentId(buildUuid(31))
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs, readResult = GetSubstrateComponentsResult.ReadFailed(failure))

    assertEquals(catalog.findUnavailableComponents(Set(id)), FindUnavailableComponentsResult.ReadFailed(failure))
    assertEquals(refs.displayNameWrites.get(), Vector.empty)

  final private case class Refs(
      addedComponents: AtomicReference[Vector[SubstrateComponent]] = AtomicReference(Vector.empty),
      updatedComponents: AtomicReference[Vector[SubstrateComponent]] = AtomicReference(Vector.empty),
      addedMixes: AtomicReference[Vector[SubstrateMix]] = AtomicReference(Vector.empty),
      deletedMixes: AtomicReference[Vector[UUID]] = AtomicReference(Vector.empty),
      displayNameWrites: AtomicReference[Vector[Vector[(SubstrateComponentId, String)]]] = AtomicReference(Vector.empty)
  )

  private def buildSubstrateCatalog(
      refs: Refs,
      readResult: GetSubstrateComponentsResult = GetSubstrateComponentsResult.Read(Vector.empty),
      addResult: AddSubstrateComponentResult = AddSubstrateComponentResult.AddFailed(RuntimeException("unexpected add")),
      getResult: GetSubstrateComponentResult = GetSubstrateComponentResult.RecordMissing,
      updateResult: UpdateSubstrateComponentResult = UpdateSubstrateComponentResult.Updated,
      mixReadResult: GetSubstrateMixesResult = GetSubstrateMixesResult.Read(Vector.empty),
      mixAddResult: SaveSubstrateMixResult = SaveSubstrateMixResult.SaveFailed(RuntimeException("unexpected save")),
      mixDeleteResult: DeleteSubstrateMixResult = DeleteSubstrateMixResult.Deleted,
      nextId: () => UUID = () => buildUuid(31)
  ) =
    val metrics = new SubstrateCatalogMetricsApi:
      def setComponentDisplayNames(components: Vector[(SubstrateComponentId, String)]): Unit =
        refs.displayNameWrites.updateAndGet(_ :+ components): Unit
    val store = new SubstrateStore:
      override def getSubstrateComponents: GetSubstrateComponentsResult                          = readResult
      override def getSubstrateComponent(id: SubstrateComponentId): GetSubstrateComponentResult  = getResult
      override def addSubstrateComponent(value: SubstrateComponent): AddSubstrateComponentResult =
        refs.addedComponents.updateAndGet(_ :+ value).pipe(_ => addResult)
      override def updateSubstrateComponent(value: SubstrateComponent): UpdateSubstrateComponentResult =
        refs.updatedComponents.updateAndGet(_ :+ value).pipe(_ => updateResult)
      override def getSubstrateMixes: GetSubstrateMixesResult                    = mixReadResult
      override def saveSubstrateMix(value: SubstrateMix): SaveSubstrateMixResult =
        refs.addedMixes.updateAndGet(_ :+ value).pipe(_ => mixAddResult)
      override def deleteSubstrateMix(id: UUID): DeleteSubstrateMixResult =
        refs.deletedMixes.updateAndGet(_ :+ id).pipe(_ => mixDeleteResult)
    SubstrateCatalog.make(using store, () => nextId())(using log, metrics)
