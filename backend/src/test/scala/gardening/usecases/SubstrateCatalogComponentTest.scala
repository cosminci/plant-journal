package gardening.usecases

import cats.syntax.option.*
import gardening.capabilities.{IdGenerator, TestImplicits}
import gardening.domain.*
import gardening.ports.SubstrateComponentStore.*
import gardening.ports.SubstrateMixStore.*
import gardening.ports.{SubstrateCatalogMetricsApi, SubstrateComponentStore, SubstrateMixStore}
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
    val store     = ScriptedSubstrateComponentStore(addition = AddSubstrateComponentResult.Added(component))
    val catalog   = buildSubstrateCatalog(store)

    assertEquals(catalog.addSubstrateComponent(data), AddSubstrateComponentResult.Added(component))
    assertEquals(store.added.get(), Vector(component))
    assertEquals(store.updated.get(), Vector.empty)

  test("should list substrate components"):
    val data      = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val component = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val catalog   = buildSubstrateCatalog(ScriptedSubstrateComponentStore(entries = GetSubstrateComponentsResult.Read(Vector(component))))

    assertEquals(catalog.getSubstrateComponents, GetSubstrateComponentsResult.Read(Vector(component)))

  test("should edit an active substrate component's data while preserving its status"):
    val withoutInfo = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val previous    = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val revised     = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("washed").some)
    val cases       = List((before = withoutInfo, after = previous), (before = previous, after = previous), (before = previous, after = revised))
    cases.foreach: scenario =>
      val existing = SubstrateComponent(SubstrateComponentId(buildUuid(31)), scenario.before, SubstrateComponentStatus.Active)
      val edited   = existing.copy(data = scenario.after)
      val store    = ScriptedSubstrateComponentStore(stored = GetSubstrateComponentResult.Read(existing))
      val catalog  = buildSubstrateCatalog(store)

      assertEquals(catalog.editSubstrateComponent(existing.id, scenario.after), ChangeSubstrateComponentResult.Updated(edited))
      assertEquals(store.updated.get(), Vector(edited))

  test("should archive an active substrate component"):
    val data     = SubstrateComponentData(SubstrateComponentName("Pumice"), SubstrateComponentInfo("porous").some)
    val existing = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val archived = existing.copy(status = SubstrateComponentStatus.Archived)
    val store    = ScriptedSubstrateComponentStore(stored = GetSubstrateComponentResult.Read(existing))
    val catalog  = buildSubstrateCatalog(store)

    assertEquals(catalog.archiveSubstrateComponent(existing.id), ChangeSubstrateComponentResult.Updated(archived))
    assertEquals(store.updated.get(), Vector(archived))

  test("should reject editing or archiving a missing substrate component without writing"):
    val id      = SubstrateComponentId(buildUuid(31))
    val data    = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val store   = ScriptedSubstrateComponentStore()
    val catalog = buildSubstrateCatalog(store)

    assertEquals(catalog.editSubstrateComponent(id, data), ChangeSubstrateComponentResult.ComponentMissing)
    assertEquals(catalog.archiveSubstrateComponent(id), ChangeSubstrateComponentResult.ComponentMissing)
    assertEquals(store.updated.get(), Vector.empty)

  test("should reject editing or re-archiving an already-archived substrate component without writing"):
    val data     = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val archived = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Archived)
    val store    = ScriptedSubstrateComponentStore(stored = GetSubstrateComponentResult.Read(archived))
    val catalog  = buildSubstrateCatalog(store)

    assertEquals(catalog.editSubstrateComponent(archived.id, data), ChangeSubstrateComponentResult.ComponentArchived)
    assertEquals(catalog.archiveSubstrateComponent(archived.id), ChangeSubstrateComponentResult.ComponentArchived)
    assertEquals(store.updated.get(), Vector.empty)

  private val mixId     = buildUuid(41)
  private val substrate =
    Substrate.of(List(SubstratePart(SubstrateComponentId(buildUuid(31)), share = 100))).getOrElse(fail("invalid test substrate"))
  private val mixName       = SubstrateMixName("Cactus mix")
  private val maybeMixNotes = SubstrateMixNotes("Free-draining").some
  private val mix           = SubstrateMix(mixId, mixName, maybeMixNotes, substrate)

  test("should list saved substrate mixes"):
    val catalog = buildSubstrateCatalog(mixes = ScriptedSubstrateMixStore(entries = GetSubstrateMixesResult.Read(Vector(mix))))

    val readResult = catalog.getSubstrateMixes

    assertEquals(readResult, GetSubstrateMixesResult.Read(Vector(mix)))

  test("should assign an identifier when saving a substrate mix"):
    val mixes   = ScriptedSubstrateMixStore(saving = SaveSubstrateMixResult.Saved(mix))
    val catalog = buildSubstrateCatalog(mixes = mixes, nextId = mixId)

    val addResult = catalog.addSubstrateMix(mixName, maybeMixNotes, substrate)

    assertEquals(addResult, AddSubstrateMixResult.Added(mix))
    assertEquals(mixes.saved.get(), Vector(mix))

  test("should reject saving a substrate mix with the same components and shares as an existing one"):
    val mixes   = ScriptedSubstrateMixStore(entries = GetSubstrateMixesResult.Read(Vector(mix)))
    val catalog = buildSubstrateCatalog(mixes = mixes)

    val addResult = catalog.addSubstrateMix(SubstrateMixName("Another name"), none, substrate)

    assertEquals(addResult, AddSubstrateMixResult.DuplicateSubstrate)
    assertEquals(mixes.saved.get(), Vector.empty)

  test("should permanently delete a saved substrate mix"):
    val mixes   = ScriptedSubstrateMixStore()
    val catalog = buildSubstrateCatalog(mixes = mixes)

    val deleteResult = catalog.deleteSubstrateMix(mixId)

    assertEquals(deleteResult, DeleteSubstrateMixResult.Deleted)
    assertEquals(mixes.deleted.get(), Vector(mixId))

  test("should preserve substrate component read and add failures"):
    val data    = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val id      = SubstrateComponentId(buildUuid(31))
    val failure = RuntimeException("storage unavailable")
    val store   = ScriptedSubstrateComponentStore(
      entries = GetSubstrateComponentsResult.ReadFailed(failure),
      stored = GetSubstrateComponentResult.ReadFailed(failure),
      addition = AddSubstrateComponentResult.AddFailed(failure)
    )
    val catalog = buildSubstrateCatalog(store)

    val readResult    = catalog.getSubstrateComponents
    val addResult     = catalog.addSubstrateComponent(data)
    val editResult    = catalog.editSubstrateComponent(id, data)
    val archiveResult = catalog.archiveSubstrateComponent(id)

    assertEquals(readResult, GetSubstrateComponentsResult.ReadFailed(failure))
    assertEquals(addResult, AddSubstrateComponentResult.AddFailed(failure))
    assertEquals(editResult, ChangeSubstrateComponentResult.UpdateFailed(failure))
    assertEquals(archiveResult, ChangeSubstrateComponentResult.UpdateFailed(failure))
    assertEquals(store.added.get(), Vector(SubstrateComponent(id, data, SubstrateComponentStatus.Active)))
    assertEquals(store.updated.get(), Vector.empty)

  test("should preserve substrate component update failures"):
    val data      = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val component = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val failure   = RuntimeException("write unavailable")
    val store     = ScriptedSubstrateComponentStore(
      stored = GetSubstrateComponentResult.Read(component),
      revision = UpdateSubstrateComponentResult.UpdateFailed(failure)
    )
    val catalog = buildSubstrateCatalog(store)

    val editResult    = catalog.editSubstrateComponent(component.id, data)
    val archiveResult = catalog.archiveSubstrateComponent(component.id)

    assertEquals(editResult, ChangeSubstrateComponentResult.UpdateFailed(failure))
    assertEquals(archiveResult, ChangeSubstrateComponentResult.UpdateFailed(failure))
    assertEquals(store.updated.get(), Vector(component, component.copy(status = SubstrateComponentStatus.Archived)))

  test("should preserve substrate mix read and delete catalog failures"):
    val failure = RuntimeException("storage unavailable")
    val mixes   =
      ScriptedSubstrateMixStore(entries = GetSubstrateMixesResult.ReadFailed(failure), deletion = DeleteSubstrateMixResult.DeleteFailed(failure))
    val catalog = buildSubstrateCatalog(mixes = mixes)

    val readResult   = catalog.getSubstrateMixes
    val addResult    = catalog.addSubstrateMix(mixName, maybeMixNotes, substrate)
    val deleteResult = catalog.deleteSubstrateMix(mixId)

    assertEquals(readResult, GetSubstrateMixesResult.ReadFailed(failure))
    assertEquals(addResult, AddSubstrateMixResult.AddFailed(failure))
    assertEquals(deleteResult, DeleteSubstrateMixResult.DeleteFailed(failure))
    assertEquals(mixes.saved.get(), Vector.empty)
    assertEquals(mixes.deleted.get(), Vector(mixId))

  test("should preserve substrate mix write failures once the mix is known not to be a duplicate"):
    val failure = RuntimeException("storage unavailable")
    val mixes   = ScriptedSubstrateMixStore(saving = SaveSubstrateMixResult.SaveFailed(failure))
    val catalog = buildSubstrateCatalog(mixes = mixes, nextId = mixId)

    val addResult = catalog.addSubstrateMix(mixName, maybeMixNotes, substrate)

    assertEquals(addResult, AddSubstrateMixResult.AddFailed(failure))
    assertEquals(mixes.saved.get(), Vector(mix))

  test("should report unknown and archived selected components as unavailable"):
    val data      = SubstrateComponentData(SubstrateComponentName("Pumice"), none)
    val component = SubstrateComponent(SubstrateComponentId(buildUuid(31)), data, SubstrateComponentStatus.Active)
    val archived  = SubstrateComponent(SubstrateComponentId(buildUuid(32)), data, SubstrateComponentStatus.Archived)
    val unknownId = SubstrateComponentId(buildUuid(33))
    val catalog   = buildSubstrateCatalog(ScriptedSubstrateComponentStore(entries = GetSubstrateComponentsResult.Read(Vector(component, archived))))

    val result = catalog.findUnavailable(Set(component.id, archived.id, unknownId))

    assertEquals(result, FindUnavailableComponentsResult.Checked(Set(archived.id, unknownId)))

  test("should preserve a catalog read failure when finding unavailable components"):
    val failure = RuntimeException("storage unavailable")
    val id      = SubstrateComponentId(buildUuid(31))
    val catalog = buildSubstrateCatalog(ScriptedSubstrateComponentStore(entries = GetSubstrateComponentsResult.ReadFailed(failure)))

    assertEquals(catalog.findUnavailable(Set(id)), FindUnavailableComponentsResult.ReadFailed(failure))

  final private class ScriptedSubstrateComponentStore(
      entries: GetSubstrateComponentsResult = GetSubstrateComponentsResult.Read(Vector.empty),
      stored: GetSubstrateComponentResult = GetSubstrateComponentResult.RecordMissing,
      addition: AddSubstrateComponentResult = AddSubstrateComponentResult.AddFailed(RuntimeException("unexpected add")),
      revision: UpdateSubstrateComponentResult = UpdateSubstrateComponentResult.Updated
  ) extends SubstrateComponentStore:
    val added   = AtomicReference(Vector.empty[SubstrateComponent])
    val updated = AtomicReference(Vector.empty[SubstrateComponent])

    def list: GetSubstrateComponentsResult                                    = entries
    def read(id: SubstrateComponentId): GetSubstrateComponentResult           = stored
    def add(component: SubstrateComponent): AddSubstrateComponentResult       = added.updateAndGet(_ :+ component).pipe(_ => addition)
    def update(component: SubstrateComponent): UpdateSubstrateComponentResult = updated.updateAndGet(_ :+ component).pipe(_ => revision)

  final private class ScriptedSubstrateMixStore(
      entries: GetSubstrateMixesResult = GetSubstrateMixesResult.Read(Vector.empty),
      saving: SaveSubstrateMixResult = SaveSubstrateMixResult.SaveFailed(RuntimeException("unexpected save")),
      deletion: DeleteSubstrateMixResult = DeleteSubstrateMixResult.Deleted
  ) extends SubstrateMixStore:
    val saved   = AtomicReference(Vector.empty[SubstrateMix])
    val deleted = AtomicReference(Vector.empty[UUID])

    def list: GetSubstrateMixesResult                   = entries
    def save(mix: SubstrateMix): SaveSubstrateMixResult = saved.updateAndGet(_ :+ mix).pipe(_ => saving)
    def delete(id: UUID): DeleteSubstrateMixResult      = deleted.updateAndGet(_ :+ id).pipe(_ => deletion)

  private def buildSubstrateCatalog(
      components: SubstrateComponentStore = ScriptedSubstrateComponentStore(),
      mixes: SubstrateMixStore = ScriptedSubstrateMixStore(),
      nextId: UUID = buildUuid(31)
  ) =
    given SubstrateCatalogMetricsApi = _ => ()
    SubstrateCatalog.make(using components, mixes, () => nextId)
