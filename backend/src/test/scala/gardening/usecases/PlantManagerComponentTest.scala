package gardening.usecases

import cats.syntax.option.*
import gardening.capabilities.{ExclusiveLock, TestImplicits}
import gardening.domain.*
import gardening.domain.plants.*
import gardening.ports.PlantStore.*
import gardening.ports.SubstrateStore.*
import gardening.ports.{PlantManagerMetricsApi, PlantStore}
import gardening.usecases.PlantManager.{ArchivePlantResult, CreatePlantResult, EditPlantResult}
import gardening.usecases.SubstrateCatalog.{AddSubstrateMixResult, ChangeSubstrateComponentResult, FindUnavailableComponentsResult}
import io.github.iltotore.iron.{autoRefine, *}

import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import scala.language.experimental.captureChecking
import scala.util.chaining.scalaUtilChainingOps

class PlantManagerComponentTest extends munit.FunSuite with TestImplicits:

  test("should register an active plant with its initial substrate"):
    val perlite      = SubstrateComponentId(buildUuid(3))
    val substrate    = Substrate.of(List(SubstratePart(perlite, share = 100))).getOrElse(fail("invalid test substrate"))
    val details      = PlantDetails(Species("Ficus lyrata"), Nickname("Fern").some, Location("Balcony"), substrate, PlantStatus.Active)
    val registeredAt = Instant.EPOCH
    val id           = buildUuid(1)
    val expected     = Plant(PlantId(id.toString), details, registeredAt)
    val refs         = Refs()
    val manager      = buildPlantManager(refs)

    val createResult = manager.create(details.species, details.maybeNickname, details.location, substrate)

    assertEquals(createResult, CreatePlantResult.Created(expected))
    assertEquals(refs.createdPlants.get(), Vector(expected))
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  private val perlite          = SubstrateComponentId(buildUuid(3))
  private val initialSubstrate = Substrate.of(List(SubstratePart(perlite, share = 100))).getOrElse(fail("invalid test substrate"))
  private val initialDetails = PlantDetails(Species("Ficus lyrata"), Nickname("Fern").some, Location("Balcony"), initialSubstrate, PlantStatus.Active)
  private val plant          = Plant(PlantId(buildUuid(1).toString), initialDetails, registeredAt = Instant.EPOCH)

  test("should replace an active plant's details and validate its new substrate"):
    val leca      = SubstrateComponentId(buildUuid(7))
    val substrate = Substrate.of(List(SubstratePart(leca, share = 100))).getOrElse(fail("invalid test substrate"))
    val species   = Species("Monstera deliciosa")
    val location  = Location("Living room")
    val expected  = plant.copy(details = plant.details.copy(species, maybeNickname = None, location, substrate))
    val refs      = Refs()
    val manager   = buildPlantManager(refs)

    val editResult = manager.edit(plant.id, species, maybeNickname = None, location, substrate)

    assertEquals(editResult, EditPlantResult.Edited(expected))
    assertEquals(refs.updatedPlants.get(), Vector(expected))
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  test("should archive an active plant even if its substrate is unavailable and refresh attention after saving"):
    val archived = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))
    val refs     = Refs()
    val manager  = buildPlantManager(refs, componentCheck = FindUnavailableComponentsResult.Checked(Set(perlite)))

    val archiveResult = manager.archive(plant.id)

    assertEquals(archiveResult, ArchivePlantResult.Archived)
    assertEquals(refs.updatedPlants.get(), Vector(archived))
    assertEquals(refs.attentionRefreshes.get(), Vector(()))

  test("should list active and archived plants"):
    val otherActive      = plant.copy(id = PlantId(buildUuid(2).toString))
    val archived         = plant.copy(id = PlantId(buildUuid(9).toString), details = plant.details.copy(status = PlantStatus.Archived))
    val activePlants     = Vector(plant, otherActive)
    val archivedPlants   = Vector(archived)
    val plantListResults = Map(
      PlantStatus.Active   -> ListPlantsResult.Listed(activePlants),
      PlantStatus.Archived -> ListPlantsResult.Listed(archivedPlants)
    )
    val manager = buildPlantManager(plantListResults = plantListResults)

    val activePlantsResult   = manager.list(PlantStatus.Active)
    val archivedPlantsResult = manager.list(PlantStatus.Archived)

    assertEquals(activePlantsResult, ListPlantsResult.Listed(activePlants))
    assertEquals(archivedPlantsResult, ListPlantsResult.Listed(archivedPlants))

  test("should report a failed archived plant read"):
    val failure          = RuntimeException("archived read failed")
    val plantListResults = Map(PlantStatus.Archived -> ListPlantsResult.ReadFailed(failure))
    val manager          = buildPlantManager(plantListResults = plantListResults)

    val archivedPlantsResult = manager.list(PlantStatus.Archived)

    assertEquals(archivedPlantsResult, ListPlantsResult.ReadFailed(failure))

  private val countFailure = RuntimeException("count unavailable")
  List(CountArchivedPlantsResult.Counted(4L), CountArchivedPlantsResult.ReadFailed(countFailure)).foreach: expected =>
    test(s"should return $expected from the archived count independently of plant lists"):
      val manager = buildPlantManager(countArchivedResult = expected)

      val countArchivedResult = manager.countArchived

      assertEquals(countArchivedResult, expected)

  final private case class CatalogCheckCase(check: FindUnavailableComponentsResult, registration: CreatePlantResult, edit: EditPlantResult)
  private val leca           = SubstrateComponentId(buildUuid(7))
  private val catalogOffline = RuntimeException("catalog unavailable")
  private val unavailable    =
    CatalogCheckCase(FindUnavailableComponentsResult.Checked(Set(leca)), CreatePlantResult.UnknownComponent, EditPlantResult.UnknownComponent)
  private val unreadableCatalog = CatalogCheckCase(
    FindUnavailableComponentsResult.ReadFailed(catalogOffline),
    CreatePlantResult.CatalogReadFailed(catalogOffline),
    EditPlantResult.CatalogReadFailed(catalogOffline)
  )
  List(unavailable, unreadableCatalog).foreach: scenario =>
    test(s"should return ${scenario.registration} and ${scenario.edit} without writing a plant"):
      val substrate = Substrate.of(List(SubstratePart(leca, share = 100))).getOrElse(fail("invalid test substrate"))
      val details   = plant.details
      val refs      = Refs()
      val manager   = buildPlantManager(refs, componentCheck = scenario.check)

      val createResult = manager.create(details.species, details.maybeNickname, details.location, substrate)
      val editResult   = manager.edit(plant.id, details.species, details.maybeNickname, details.location, substrate)

      assertEquals(createResult, scenario.registration)
      assertEquals(editResult, scenario.edit)
      assertEquals(refs.createdPlants.get(), Vector.empty)
      assertEquals(refs.updatedPlants.get(), Vector.empty)

  test("should report a failed registration write"):
    val failure  = RuntimeException("plant store unavailable")
    val details  = plant.details
    val now      = Instant.EPOCH
    val nextId   = buildUuid(2)
    val expected = Plant(PlantId(nextId.toString), details, now)
    val refs     = Refs()
    val manager  = buildPlantManager(refs, addResult = AddPlantResult.AddFailed(failure), nextId = nextId)

    val createResult = manager.create(details.species, details.maybeNickname, details.location, details.substrate)

    assertEquals(createResult, CreatePlantResult.CreateFailed(failure))
    assertEquals(refs.createdPlants.get(), Vector(expected))
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  final private case class PlantReadCase(plantReadResult: ReadPlantResult, edit: EditPlantResult, archive: ArchivePlantResult)
  private val plantOffline  = RuntimeException("plant store unavailable")
  private val archivedPlant = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))
  List(
    PlantReadCase(ReadPlantResult.RecordMissing, EditPlantResult.PlantMissing, ArchivePlantResult.PlantMissing),
    PlantReadCase(ReadPlantResult.Found(archivedPlant), EditPlantResult.PlantArchived, ArchivePlantResult.PlantArchived),
    PlantReadCase(ReadPlantResult.ReadFailed(plantOffline), EditPlantResult.EditFailed(plantOffline), ArchivePlantResult.ArchiveFailed(plantOffline))
  ).foreach: scenario =>
    test(s"should return ${scenario.edit} and ${scenario.archive} without writing"):
      val substrate = Substrate.of(List(SubstratePart(leca, share = 100))).getOrElse(fail("invalid test substrate"))
      val details   = plant.details
      val refs      = Refs()
      val manager   = buildPlantManager(refs, plantReadResult = scenario.plantReadResult)

      val editResult    = manager.edit(plant.id, details.species, details.maybeNickname, details.location, substrate)
      val archiveResult = manager.archive(plant.id)

      assertEquals(editResult, scenario.edit)
      assertEquals(archiveResult, scenario.archive)
      assertEquals(refs.updatedPlants.get(), Vector.empty)
      assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  final private case class PlantWriteCase(write: UpdatePlantResult, edit: EditPlantResult, archive: ArchivePlantResult)
  private val updateFailed = PlantWriteCase(
    UpdatePlantResult.UpdateFailed(plantOffline),
    EditPlantResult.EditFailed(plantOffline),
    ArchivePlantResult.ArchiveFailed(plantOffline)
  )
  List(
    PlantWriteCase(UpdatePlantResult.PlantMissing, EditPlantResult.PlantMissing, ArchivePlantResult.PlantMissing),
    PlantWriteCase(UpdatePlantResult.TransitionRejected, EditPlantResult.PlantArchived, ArchivePlantResult.PlantArchived),
    updateFailed
  ).foreach: scenario =>
    test(s"should report ${scenario.write} after attempting edits and archives without refreshing attention"):
      val details = plant.details.copy(location = Location("Kitchen"))
      val edited  = plant.copy(details = details)
      val refs    = Refs()
      val manager = buildPlantManager(refs, updateResult = scenario.write)

      val editResult    = manager.edit(plant.id, details.species, details.maybeNickname, details.location, details.substrate)
      val archiveResult = manager.archive(plant.id)

      assertEquals(editResult, scenario.edit)
      assertEquals(archiveResult, scenario.archive)
      assertEquals(refs.updatedPlants.get(), Vector(edited, archivedPlant))
      assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  final private case class Refs():
    val createdPlants      = AtomicReference(Vector.empty[Plant])
    val updatedPlants      = AtomicReference(Vector.empty[Plant])
    val attentionRefreshes = AtomicReference(Vector.empty[Unit])

  private def buildPlantManager(
      refs: Refs = Refs(),
      addResult: AddPlantResult = AddPlantResult.Added,
      plantListResults: Map[PlantStatus, ListPlantsResult] = Map.empty,
      countArchivedResult: => CountArchivedPlantsResult = fail("unexpected archived count"),
      plantReadResult: ReadPlantResult = ReadPlantResult.Found(plant),
      updateResult: UpdatePlantResult = UpdatePlantResult.Updated,
      componentCheck: FindUnavailableComponentsResult = FindUnavailableComponentsResult.Checked(Set.empty),
      now: Instant = Instant.EPOCH,
      nextId: UUID = buildUuid(1)
  ) =
    val store = new PlantStore:
      def add(plant: Plant): AddPlantResult =
        refs.createdPlants.updateAndGet(_ :+ plant).pipe(_ => addResult)
      def list(status: PlantStatus): ListPlantsResult =
        plantListResults.getOrElse(status, fail(s"unexpected plant list: $status"))
      def countArchived: CountArchivedPlantsResult = countArchivedResult
      def read(plant: PlantId): ReadPlantResult    = plantReadResult
      def update(plant: Plant): UpdatePlantResult  =
        refs.updatedPlants.updateAndGet(_ :+ plant).pipe(_ => updateResult)
    val substrateCatalog = new SubstrateCatalog:
      def findUnavailableComponents(selected: Set[SubstrateComponentId]): FindUnavailableComponentsResult =
        componentCheck
      def getSubstrateComponents: GetSubstrateComponentsResult                             = fail("unexpected component list")
      def addSubstrateComponent(data: SubstrateComponentData): AddSubstrateComponentResult = fail("unexpected component insert")
      def editSubstrateComponent(id: SubstrateComponentId, data: SubstrateComponentData): ChangeSubstrateComponentResult =
        fail("unexpected component edit")
      def archiveSubstrateComponent(id: SubstrateComponentId): ChangeSubstrateComponentResult = fail("unexpected component archive")
      def getSubstrateMixes: GetSubstrateMixesResult                                          = fail("unexpected mix list")
      def addSubstrateMix(name: SubstrateMixName, maybeNotes: Option[SubstrateMixNotes], substrate: Substrate): AddSubstrateMixResult =
        fail("unexpected mix insert")
      def deleteSubstrateMix(id: UUID): DeleteSubstrateMixResult = fail("unexpected mix deletion")
    val held = ReentrantLock()
    val lock = new ExclusiveLock:
      def exclusively[A](operation: => A): A =
        held.lock()
        try operation
        finally held.unlock()
    val refreshAttention = () =>
      assert(!held.isHeldByCurrentThread, "attention refresh must run outside the plant write lock")
      val _ = refs.attentionRefreshes.updateAndGet(_ :+ ())
    given PlantManagerMetricsApi with
      def setPlantsCount(status: PlantStatus, count: Long): Unit                              = ()
      def incrementSubstrateComponent(component: SubstrateComponentId): Unit                  = ()
      def setPlantsDisplayNames(status: PlantStatus, plants: Vector[(PlantId, String)]): Unit = ()
    PlantManager.make(using store, substrateCatalog, () => nextId, () => now, lock, refreshAttention)
