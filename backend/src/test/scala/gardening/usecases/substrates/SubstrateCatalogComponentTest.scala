package gardening.usecases.substrates

import cats.syntax.option.*
import gardening.capabilities.{IdGenerator, TestImplicits}
import gardening.domain.*
import gardening.usecases.substrates.SubstrateCatalog.{AddSubstrateMixResult, ChangeSubstrateComponentResult}
import gardening.usecases.substrates.SubstrateComponentReader.FindUnavailableComponentsResult
import gardening.usecases.substrates.SubstrateComponentStore.*
import gardening.usecases.substrates.SubstrateMixStore.*
import gardening.usecases.substrates.{SubstrateCatalogMetricsApi, SubstrateComponentStore, SubstrateMixStore}
import io.github.iltotore.iron.autoRefine

import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.scalaUtilChainingOps

class SubstrateCatalogComponentTest extends munit.FunSuite with TestImplicits:

  test("should add an active substrate component with a generated identifier"):
    val data       = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val component  = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val components = ComponentReplies(add = AddSubstrateComponentResult.Added(component))
    val refs       = Refs()
    val catalog    = buildSubstrateCatalog(refs, components, nextId = buildUuid(31))

    val addResult = catalog.addSubstrateComponent(data)

    assertEquals(addResult, AddSubstrateComponentResult.Added(component))
    assertEquals(refs.addedComponents.get(), Vector(component))
    assertEquals(refs.updatedComponents.get(), Vector.empty)

  test("should list substrate components"):
    val data      = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val component = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val catalog   = buildSubstrateCatalog(components = ComponentReplies(list = GetSubstrateComponentsResult.Read(Vector(component))))

    val getResult = catalog.getSubstrateComponents

    assertEquals(getResult, GetSubstrateComponentsResult.Read(Vector(component)))

  test("should edit an active substrate component's data while preserving its status"):
    val withoutInfo = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val previous    = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val revised     = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("washed").some)
    val cases       = List((before = withoutInfo, after = previous), (before = previous, after = previous), (before = previous, after = revised))
    cases.foreach: scenario =>
      val existing   = SubstrateComponent(SubstrateComponentId(buildUuid(31)), scenario.before, SubstrateComponentStatus.Active)
      val edited     = existing.copy(data = scenario.after)
      val components = ComponentReplies(read = GetSubstrateComponentResult.Read(existing), update = UpdateSubstrateComponentResult.Updated)
      val refs       = Refs()
      val catalog    = buildSubstrateCatalog(refs, components)

      val editResult = catalog.editSubstrateComponent(existing.id, scenario.after)

      assertEquals(editResult, ChangeSubstrateComponentResult.Updated(edited))
      assertEquals(refs.updatedComponents.get(), Vector(edited))

  test("should archive an active substrate component"):
    val data       = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val existing   = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val archived   = existing.copy(status = SubstrateComponentStatus.Archived)
    val components = ComponentReplies(read = GetSubstrateComponentResult.Read(existing), update = UpdateSubstrateComponentResult.Updated)
    val refs       = Refs()
    val catalog    = buildSubstrateCatalog(refs, components)

    val archiveResult = catalog.archiveSubstrateComponent(existing.id)

    assertEquals(archiveResult, ChangeSubstrateComponentResult.Updated(archived))
    assertEquals(refs.updatedComponents.get(), Vector(archived))

  test("should reject editing or archiving a missing substrate component without writing"):
    val id         = SubstrateComponentId(buildUuid(31))
    val data       = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val components = ComponentReplies(read = GetSubstrateComponentResult.RecordMissing)
    val refs       = Refs()
    val catalog    = buildSubstrateCatalog(refs, components)

    val editResult    = catalog.editSubstrateComponent(id, data)
    val archiveResult = catalog.archiveSubstrateComponent(id)

    assertEquals(editResult, ChangeSubstrateComponentResult.ComponentMissing)
    assertEquals(archiveResult, ChangeSubstrateComponentResult.ComponentMissing)
    assertEquals(refs.updatedComponents.get(), Vector.empty)

  test("should reject editing or re-archiving an already-archived substrate component without writing"):
    val data       = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val archived   = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Archived)
    val components = ComponentReplies(read = GetSubstrateComponentResult.Read(archived))
    val refs       = Refs()
    val catalog    = buildSubstrateCatalog(refs, components)

    val editResult    = catalog.editSubstrateComponent(archived.id, data)
    val archiveResult = catalog.archiveSubstrateComponent(archived.id)

    assertEquals(editResult, ChangeSubstrateComponentResult.ComponentArchived)
    assertEquals(archiveResult, ChangeSubstrateComponentResult.ComponentArchived)
    assertEquals(refs.updatedComponents.get(), Vector.empty)

  private val mixId     = buildUuid(41)
  private val substrate =
    Substrate.of(List(SubstratePart(SubstrateComponentId(buildUuid(31)), share = 100))).getOrElse(fail("invalid test substrate"))
  private val mixName       = SubstrateMixName("Cactus mix")
  private val maybeMixNotes = SubstrateMixNotes("Free-draining").some
  private val mix           = SubstrateMix(mixId, mixName, maybeMixNotes, substrate)

  test("should list saved substrate mixes"):
    val catalog = buildSubstrateCatalog(mixes = MixReplies(list = GetSubstrateMixesResult.Read(Vector(mix))))

    val readResult = catalog.getSubstrateMixes

    assertEquals(readResult, GetSubstrateMixesResult.Read(Vector(mix)))

  test("should assign an identifier when saving a substrate mix"):
    val mixes   = MixReplies(list = GetSubstrateMixesResult.Read(Vector.empty), save = SaveSubstrateMixResult.Saved(mix))
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs, mixes = mixes, nextId = mixId)

    val addResult = catalog.addSubstrateMix(mixName, maybeMixNotes, substrate)

    assertEquals(addResult, AddSubstrateMixResult.Added(mix))
    assertEquals(refs.savedMixes.get(), Vector(mix))

  test("should reject saving a substrate mix with the same components and shares as an existing one"):
    val mixes   = MixReplies(list = GetSubstrateMixesResult.Read(Vector(mix)))
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs, mixes = mixes)

    val addResult = catalog.addSubstrateMix(SubstrateMixName("Another name"), none, substrate)

    assertEquals(addResult, AddSubstrateMixResult.DuplicateSubstrate)
    assertEquals(refs.savedMixes.get(), Vector.empty)

  test("should permanently delete a saved substrate mix"):
    val mixes   = MixReplies(delete = DeleteSubstrateMixResult.Deleted)
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs, mixes = mixes)

    val deleteResult = catalog.deleteSubstrateMix(mixId)

    assertEquals(deleteResult, DeleteSubstrateMixResult.Deleted)
    assertEquals(refs.deletedMixes.get(), Vector(mixId))

  test("should preserve substrate component read and add failures"):
    val data       = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val id         = SubstrateComponentId(buildUuid(31))
    val failure    = RuntimeException("storage unavailable")
    val components = ComponentReplies(
      list = GetSubstrateComponentsResult.ReadFailed(failure),
      read = GetSubstrateComponentResult.ReadFailed(failure),
      add = AddSubstrateComponentResult.AddFailed(failure)
    )
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs, components, nextId = buildUuid(31))

    val readResult    = catalog.getSubstrateComponents
    val addResult     = catalog.addSubstrateComponent(data)
    val editResult    = catalog.editSubstrateComponent(id, data)
    val archiveResult = catalog.archiveSubstrateComponent(id)

    assertEquals(readResult, GetSubstrateComponentsResult.ReadFailed(failure))
    assertEquals(addResult, AddSubstrateComponentResult.AddFailed(failure))
    assertEquals(editResult, ChangeSubstrateComponentResult.UpdateFailed(failure))
    assertEquals(archiveResult, ChangeSubstrateComponentResult.UpdateFailed(failure))
    assertEquals(refs.addedComponents.get(), Vector(SubstrateComponent(id, data, SubstrateComponentStatus.Active)))
    assertEquals(refs.updatedComponents.get(), Vector.empty)

  test("should preserve substrate component update failures"):
    val data       = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val component  = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val failure    = RuntimeException("write unavailable")
    val components = ComponentReplies(
      read = GetSubstrateComponentResult.Read(component),
      update = UpdateSubstrateComponentResult.UpdateFailed(failure)
    )
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs, components)

    val editResult    = catalog.editSubstrateComponent(component.id, data)
    val archiveResult = catalog.archiveSubstrateComponent(component.id)

    assertEquals(editResult, ChangeSubstrateComponentResult.UpdateFailed(failure))
    assertEquals(archiveResult, ChangeSubstrateComponentResult.UpdateFailed(failure))
    assertEquals(refs.updatedComponents.get(), Vector(component, component.copy(status = SubstrateComponentStatus.Archived)))

  test("should preserve substrate mix read and delete catalog failures"):
    val failure = RuntimeException("storage unavailable")
    val mixes   =
      MixReplies(list = GetSubstrateMixesResult.ReadFailed(failure), delete = DeleteSubstrateMixResult.DeleteFailed(failure))
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs, mixes = mixes)

    val readResult   = catalog.getSubstrateMixes
    val addResult    = catalog.addSubstrateMix(mixName, maybeMixNotes, substrate)
    val deleteResult = catalog.deleteSubstrateMix(mixId)

    assertEquals(readResult, GetSubstrateMixesResult.ReadFailed(failure))
    assertEquals(addResult, AddSubstrateMixResult.AddFailed(failure))
    assertEquals(deleteResult, DeleteSubstrateMixResult.DeleteFailed(failure))
    assertEquals(refs.savedMixes.get(), Vector.empty)
    assertEquals(refs.deletedMixes.get(), Vector(mixId))

  test("should preserve substrate mix write failures once the mix is known not to be a duplicate"):
    val failure = RuntimeException("storage unavailable")
    val mixes   = MixReplies(list = GetSubstrateMixesResult.Read(Vector.empty), save = SaveSubstrateMixResult.SaveFailed(failure))
    val refs    = Refs()
    val catalog = buildSubstrateCatalog(refs, mixes = mixes, nextId = mixId)

    val addResult = catalog.addSubstrateMix(mixName, maybeMixNotes, substrate)

    assertEquals(addResult, AddSubstrateMixResult.AddFailed(failure))
    assertEquals(refs.savedMixes.get(), Vector(mix))

  test("should report unknown and archived selected components as unavailable"):
    val data      = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val component = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val archived  = SubstrateComponent(SubstrateComponentId(buildUuid(32)), data, SubstrateComponentStatus.Archived)
    val unknownId = SubstrateComponentId(buildUuid(33))
    val catalog   = buildSubstrateCatalog(components = ComponentReplies(list = GetSubstrateComponentsResult.Read(Vector(component, archived))))

    val result = catalog.findUnavailable(Set(component.id, archived.id, unknownId))

    assertEquals(result, FindUnavailableComponentsResult.Checked(Set(archived.id, unknownId)))

  test("should preserve a catalog read failure when finding unavailable components"):
    val failure = RuntimeException("storage unavailable")
    val id      = SubstrateComponentId(buildUuid(31))
    val catalog = buildSubstrateCatalog(components = ComponentReplies(list = GetSubstrateComponentsResult.ReadFailed(failure)))

    val findUnavailableResult = catalog.findUnavailable(Set(id))

    assertEquals(findUnavailableResult, FindUnavailableComponentsResult.ReadFailed(failure))

  final private case class Refs():
    val addedComponents   = AtomicReference(Vector.empty[SubstrateComponent])
    val updatedComponents = AtomicReference(Vector.empty[SubstrateComponent])
    val savedMixes        = AtomicReference(Vector.empty[SubstrateMix])
    val deletedMixes      = AtomicReference(Vector.empty[UUID])

  final private case class ComponentReplies(
      list: GetSubstrateComponentsResult = GetSubstrateComponentsResult.Read(Vector.empty),
      read: GetSubstrateComponentResult = GetSubstrateComponentResult.RecordMissing,
      add: AddSubstrateComponentResult = AddSubstrateComponentResult.AddFailed(RuntimeException("unexpected add")),
      update: UpdateSubstrateComponentResult = UpdateSubstrateComponentResult.Updated
  )

  final private case class MixReplies(
      list: GetSubstrateMixesResult = GetSubstrateMixesResult.Read(Vector.empty),
      save: SaveSubstrateMixResult = SaveSubstrateMixResult.SaveFailed(RuntimeException("unexpected save")),
      delete: DeleteSubstrateMixResult = DeleteSubstrateMixResult.Deleted
  )

  private def buildSubstrateCatalog(
      refs: Refs = Refs(),
      components: ComponentReplies = ComponentReplies(),
      mixes: MixReplies = MixReplies(),
      nextId: UUID = buildUuid(31)
  ) =
    val componentStore = new SubstrateComponentStore:
      def list: GetSubstrateComponentsResult                              = components.list
      def read(id: SubstrateComponentId): GetSubstrateComponentResult     = components.read
      def add(component: SubstrateComponent): AddSubstrateComponentResult =
        refs.addedComponents.updateAndGet(_ :+ component).pipe(_ => components.add)
      def update(component: SubstrateComponent): UpdateSubstrateComponentResult =
        refs.updatedComponents.updateAndGet(_ :+ component).pipe(_ => components.update)
    val mixStore = new SubstrateMixStore:
      def list: GetSubstrateMixesResult                   = mixes.list
      def save(mix: SubstrateMix): SaveSubstrateMixResult = refs.savedMixes.updateAndGet(_ :+ mix).pipe(_ => mixes.save)
      def delete(id: UUID): DeleteSubstrateMixResult      = refs.deletedMixes.updateAndGet(_ :+ id).pipe(_ => mixes.delete)
    given SubstrateCatalogMetricsApi = _ => ()
    SubstrateCatalog.make(using componentStore, mixStore, () => nextId)
