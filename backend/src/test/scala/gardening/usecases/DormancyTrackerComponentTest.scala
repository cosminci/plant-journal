package gardening.usecases

import cats.data.NonEmptyList
import cats.syntax.option.*
import gardening.capabilities.{ExclusiveLock, TestImplicits}
import gardening.domain.*
import gardening.domain.plants.*
import gardening.ports.DormancyStore.{ListDormancyPeriodsResult, WriteDormancyResult}
import gardening.ports.PlantStore.*
import gardening.ports.{DormancyStore, PlantStore}
import gardening.usecases.DormancyTracker.{EditDormancyResult, ReadDormancyHistoryResult}
import io.github.iltotore.iron.{autoRefine, *}

import java.time.{Instant, LocalDate}
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import scala.language.experimental.captureChecking
import scala.util.chaining.scalaUtilChainingOps

class DormancyTrackerComponentTest extends munit.FunSuite with TestImplicits:

  private val perlite   = SubstrateComponentId(buildUuid(3))
  private val substrate = Substrate.of(List(SubstratePart(perlite, share = 100))).getOrElse(fail("invalid test substrate"))
  private val details   = PlantDetails(Species("Ficus lyrata"), Nickname("Fern").some, Location("Balcony"), substrate, PlantStatus.Active)
  private val plant     = Plant(PlantId(buildUuid(1).toString), details, registeredAt = Instant.EPOCH)

  test("should start dormancy on the day the previous period ended"):
    val start    = LocalDate.of(1970, 1, 1)
    val end      = start.plusDays(1)
    val previous = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = end.some)
    val nextId   = buildUuid(3)
    val opened   = DormancyPeriod(DormancyPeriodId(nextId.toString), startedAt = end, maybeEndedAt = None)
    val now      = DormancyDay.toMidnightInstant(end)
    val history  = ListDormancyPeriodsResult.Read(Vector(previous))
    val refs     = Refs()
    val tracker  = buildDormancyTracker(refs, now = now, historyRead = history, nextId = nextId)

    val result = tracker.edit(plant.id, DormancyEdit.Start)

    assertEquals(result, EditDormancyResult.Edited(Vector(previous, opened)))
    assertEquals(refs.periodInserts.get(), Vector(plant.id -> opened))
    assertEquals(refs.attentionRefreshes.get(), Vector(()))

  test("should end dormancy on the day it started"):
    val start    = LocalDate.of(1970, 1, 1)
    val end      = start.plusDays(1)
    val previous = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = end.some)
    val current  = DormancyPeriod(DormancyPeriodId(buildUuid(3).toString), startedAt = end, maybeEndedAt = None)
    val closed   = current.copy(maybeEndedAt = end.some)
    val now      = DormancyDay.toMidnightInstant(end)
    val history  = ListDormancyPeriodsResult.Read(Vector(previous, current))
    val refs     = Refs()
    val tracker  = buildDormancyTracker(refs, now = now, historyRead = history)

    val result = tracker.edit(plant.id, DormancyEdit.End)

    assertEquals(result, EditDormancyResult.Edited(Vector(previous, closed)))
    assertEquals(refs.periodUpdates.get(), Vector(plant.id -> NonEmptyList.one(closed)))
    assertEquals(refs.attentionRefreshes.get(), Vector(()))

  test("should preserve a period ID when correcting its dates"):
    val start     = LocalDate.of(1970, 1, 2)
    val original  = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = start.some)
    val corrected = original.copy(startedAt = start.minusDays(1))
    val updates   = NonEmptyList.one(corrected)
    val now       = DormancyDay.toMidnightInstant(start)
    val history   = ListDormancyPeriodsResult.Read(Vector(original))
    val refs      = Refs()
    val tracker   = buildDormancyTracker(refs, now = now, historyRead = history)

    val result = tracker.edit(plant.id, DormancyEdit.CorrectDates(updates))

    assertEquals(result, EditDormancyResult.Edited(Vector(corrected)))
    assertEquals(refs.periodUpdates.get(), Vector(plant.id -> updates))
    assertEquals(refs.attentionRefreshes.get(), Vector(()))

  test("should read an empty dormancy history for a plant without periods"):
    val tracker = buildDormancyTracker()

    val historyResult = tracker.readHistory(plant.id)

    assertEquals(historyResult, ReadDormancyHistoryResult.Listed(Vector.empty))

  private val plantOffline  = RuntimeException("plant store unavailable")
  private val archivedPlant = plant.copy(details = plant.details.copy(status = PlantStatus.Archived))

  test("should keep an archived plant's history readable but reject starting dormancy"):
    val start   = LocalDate.of(1970, 1, 1)
    val period  = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = start, maybeEndedAt = start.some)
    val refs    = Refs()
    val tracker =
      buildDormancyTracker(refs, plantReadResult = ReadPlantResult.Found(archivedPlant), historyRead = ListDormancyPeriodsResult.Read(Vector(period)))

    val historyResult = tracker.readHistory(plant.id)
    val editResult    = tracker.edit(plant.id, DormancyEdit.Start)

    assertEquals(historyResult, ReadDormancyHistoryResult.Listed(Vector(period)))
    assertEquals(editResult, EditDormancyResult.PlantArchived)
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  private val registrationDay = LocalDate.of(1970, 1, 1)
  private val openPeriod      = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = registrationDay, maybeEndedAt = None)
  final private case class InvalidTransition(edit: DormancyEdit, periods: Vector[DormancyPeriod], condition: String)
  List(
    InvalidTransition(DormancyEdit.Start, periods = Vector(openPeriod), condition = "a period is already open"),
    InvalidTransition(DormancyEdit.End, periods = Vector.empty, condition = "no period is open")
  ).foreach: scenario =>
    test(s"should reject ${scenario.edit} when ${scenario.condition}"):
      val refs    = Refs()
      val history = ListDormancyPeriodsResult.Read(scenario.periods)
      val tracker = buildDormancyTracker(refs, historyRead = history)

      val result = tracker.edit(plant.id, scenario.edit)

      assertEquals(result, EditDormancyResult.InvalidDates)
      assertEquals(refs.periodInserts.get(), Vector.empty)
      assertEquals(refs.periodUpdates.get(), Vector.empty)
      assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  private val nextDay        = registrationDay.plusDays(1)
  private val previousPeriod = DormancyPeriod(DormancyPeriodId(buildUuid(3).toString), startedAt = registrationDay, maybeEndedAt = nextDay.some)
  private val currentPeriod  = openPeriod.copy(startedAt = nextDay)
  final private case class InvalidCorrection(reason: String, updates: NonEmptyList[DormancyPeriod])
  List(
    InvalidCorrection(reason = "before registration", updates = NonEmptyList.one(previousPeriod.copy(startedAt = registrationDay.minusDays(1)))),
    InvalidCorrection(reason = "overlapping a previous period", updates = NonEmptyList.one(currentPeriod.copy(startedAt = registrationDay))),
    InvalidCorrection(reason = "in the future", updates = NonEmptyList.one(currentPeriod.copy(startedAt = nextDay.plusDays(1)))),
    InvalidCorrection(reason = "for an unknown ID", updates = NonEmptyList.one(currentPeriod.copy(id = DormancyPeriodId(buildUuid(4).toString)))),
    InvalidCorrection(reason = "with duplicate IDs", updates = NonEmptyList.of(currentPeriod, currentPeriod)),
    InvalidCorrection(reason = "that closes a period", updates = NonEmptyList.one(currentPeriod.copy(maybeEndedAt = nextDay.some)))
  ).foreach: scenario =>
    test(s"should reject a dormancy correction ${scenario.reason} without writing or refreshing attention"):
      val history = ListDormancyPeriodsResult.Read(Vector(previousPeriod, currentPeriod))
      val refs    = Refs()
      val tracker = buildDormancyTracker(refs, now = DormancyDay.toMidnightInstant(nextDay), historyRead = history)

      val result = tracker.edit(plant.id, DormancyEdit.CorrectDates(scenario.updates))

      assertEquals(result, EditDormancyResult.InvalidDates)
      assertEquals(refs.periodUpdates.get(), Vector.empty)
      assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  final private case class UnreadablePlant(plantReadResult: ReadPlantResult, history: ReadDormancyHistoryResult, edit: EditDormancyResult)
  private val missingPlant = UnreadablePlant(ReadPlantResult.RecordMissing, ReadDormancyHistoryResult.PlantMissing, EditDormancyResult.PlantMissing)
  private val failedPlantRead = UnreadablePlant(
    ReadPlantResult.ReadFailed(plantOffline),
    ReadDormancyHistoryResult.ReadFailed(plantOffline),
    EditDormancyResult.EditFailed(plantOffline)
  )
  List(missingPlant, failedPlantRead).foreach: scenario =>
    test(s"should report ${scenario.history} and ${scenario.edit} without starting dormancy"):
      val refs    = Refs()
      val tracker = buildDormancyTracker(refs, plantReadResult = scenario.plantReadResult)

      val historyResult = tracker.readHistory(plant.id)
      val editResult    = tracker.edit(plant.id, DormancyEdit.Start)

      assertEquals(historyResult, scenario.history)
      assertEquals(editResult, scenario.edit)
      assertEquals(refs.periodInserts.get(), Vector.empty)
      assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  test("should report a failed period read for both history and dormancy edits"):
    val offline = RuntimeException("dormancy store offline")
    val refs    = Refs()
    val tracker = buildDormancyTracker(refs, historyRead = ListDormancyPeriodsResult.ReadFailed(offline))

    val historyResult = tracker.readHistory(plant.id)
    val editResult    = tracker.edit(plant.id, DormancyEdit.Start)

    assertEquals(historyResult, ReadDormancyHistoryResult.ReadFailed(offline))
    assertEquals(editResult, EditDormancyResult.EditFailed(offline))
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  test("should report a failed insert when starting dormancy without refreshing attention"):
    val offline = RuntimeException("dormancy store offline")
    val nextId  = buildUuid(2)
    val period  = DormancyPeriod(DormancyPeriodId(nextId.toString), startedAt = LocalDate.of(1970, 1, 1), maybeEndedAt = None)
    val refs    = Refs()
    val tracker = buildDormancyTracker(refs, insertResult = WriteDormancyResult.WriteFailed(offline), nextId = nextId)

    val result = tracker.edit(plant.id, DormancyEdit.Start)

    assertEquals(result, EditDormancyResult.EditFailed(offline))
    assertEquals(refs.periodInserts.get(), Vector(plant.id -> period))
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  test("should report a failed period update when ending dormancy without refreshing attention"):
    val offline = RuntimeException("dormancy store offline")
    val day     = LocalDate.of(1970, 1, 1)
    val period  = DormancyPeriod(DormancyPeriodId(buildUuid(2).toString), startedAt = day, maybeEndedAt = None)
    val updates = NonEmptyList.one(period.copy(maybeEndedAt = day.some))
    val history = ListDormancyPeriodsResult.Read(Vector(period))
    val refs    = Refs()
    val tracker = buildDormancyTracker(refs, historyRead = history, periodUpdateResult = WriteDormancyResult.WriteFailed(offline))

    val result = tracker.edit(plant.id, DormancyEdit.End)

    assertEquals(result, EditDormancyResult.EditFailed(offline))
    assertEquals(refs.periodUpdates.get(), Vector(plant.id -> updates))
    assertEquals(refs.attentionRefreshes.get(), Vector.empty)

  final private case class Refs():
    val periodInserts      = AtomicReference(Vector.empty[(PlantId, DormancyPeriod)])
    val periodUpdates      = AtomicReference(Vector.empty[(PlantId, NonEmptyList[DormancyPeriod])])
    val attentionRefreshes = AtomicReference(Vector.empty[Unit])

  private def buildDormancyTracker(
      refs: Refs = Refs(),
      plantReadResult: ReadPlantResult = ReadPlantResult.Found(plant),
      now: Instant = Instant.EPOCH,
      historyRead: ListDormancyPeriodsResult = ListDormancyPeriodsResult.Read(Vector.empty),
      insertResult: WriteDormancyResult = WriteDormancyResult.Written,
      periodUpdateResult: WriteDormancyResult = WriteDormancyResult.Written,
      nextId: UUID = buildUuid(1)
  ) =
    val plantStore = new PlantStore:
      def add(plant: Plant): AddPlantResult           = fail("unexpected plant insert")
      def list(status: PlantStatus): ListPlantsResult = fail("unexpected plant list")
      def countArchived: CountArchivedPlantsResult    = fail("unexpected archived count")
      def read(plant: PlantId): ReadPlantResult       = plantReadResult
      def update(plant: Plant): UpdatePlantResult     = fail("unexpected plant update")
    val store = new DormancyStore:
      def listPeriods(plant: PlantId): ListDormancyPeriodsResult                    = historyRead
      def insertPeriod(plant: PlantId, period: DormancyPeriod): WriteDormancyResult =
        refs.periodInserts.updateAndGet(_ :+ (plant -> period)).pipe(_ => insertResult)
      def updatePeriods(plant: PlantId, updates: NonEmptyList[DormancyPeriod]): WriteDormancyResult =
        refs.periodUpdates.updateAndGet(_ :+ (plant -> updates)).pipe(_ => periodUpdateResult)
    val held = ReentrantLock()
    val lock = new ExclusiveLock:
      def exclusively[A](operation: => A): A =
        held.lock()
        try operation
        finally held.unlock()
    val refreshAttention = () =>
      assert(!held.isHeldByCurrentThread, "attention refresh must run outside the plant write lock")
      val _ = refs.attentionRefreshes.updateAndGet(_ :+ ())
    DormancyTracker.make(using store, plantStore, () => nextId, () => now, lock, refreshAttention)
