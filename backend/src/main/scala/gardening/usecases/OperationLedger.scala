package gardening.usecases

import cats.syntax.either.*
import cats.syntax.eq.*
import cats.syntax.option.*
import gardening.capabilities.{ExclusiveLock, IdGenerator, Logger}
import gardening.domain.*
import gardening.domain.operations.*
import gardening.domain.plants.*
import gardening.ports.OperationStore.*
import gardening.ports.PlantStore.ReadPlantResult
import gardening.ports.{OperationLedgerMetricsApi, OperationStore, PlantStore}
import gardening.usecases.OperationReferenceValidator.ValidateReferencesResult

import java.time.Instant
import scala.util.chaining.scalaUtilChainingOps

import OperationLedger.{DeleteOperationResult, LogOperationResult}
import language.experimental.captureChecking

trait OperationLedger:
  def getOperations(plant: PlantId, window: OperationWindow): GetOperationsResult
  def getOperationDateRange(plant: PlantId): GetOperationDateRangeResult
  def logOperation(plant: PlantId, date: Instant, details: OperationDetails): LogOperationResult
  def editOperation(operation: OperationId, details: OperationDetails): EditOperationResult
  def deleteOperation(operation: OperationId): DeleteOperationResult

object OperationLedger:

  enum LogOperationResult:
    case Logged(id: OperationId)
    case PlantMissing
    case PlantArchived
    case InvalidReferences(reason: InvalidOperationReferences)
    case LoggingFailed(reason: Throwable)

  enum DeleteOperationResult:
    case Deleted
    case OperationMissing
    case CannotDeleteLatestRepot
    case DeleteFailed(reason: Throwable)

  def make(using
      store: OperationStore^,
      plantStore: PlantStore^,
      referenceValidator: OperationReferenceValidator^,
      ids: IdGenerator^,
      lock: ExclusiveLock^
  )(using
      log: Logger^,
      metrics: OperationLedgerMetricsApi^
  ): OperationLedger^{store, plantStore, referenceValidator, ids, lock, log, metrics} =
    new LiveOperationLedger

  final private class LiveOperationLedger(using
      store: OperationStore^,
      plantStore: PlantStore^,
      referenceValidator: OperationReferenceValidator^,
      ids: IdGenerator^,
      lock: ExclusiveLock^
  )(using log: Logger^, metrics: OperationLedgerMetricsApi^) extends OperationLedger:

    override def getOperations(plant: PlantId, window: OperationWindow): GetOperationsResult =
      store.getOperations(plant, window).tap:
        case GetOperationsResult.ReadFailed(reason) => log.error("get operations", reason)
        case _                                      => ()

    override def getOperationDateRange(plant: PlantId): GetOperationDateRangeResult =
      store.getOperationDateRange(plant).tap:
        case GetOperationDateRangeResult.ReadFailed(reason) => log.error("get operation date range", reason)
        case _                                              => ()

    override def logOperation(plant: PlantId, date: Instant, details: OperationDetails): LogOperationResult = lock.exclusively:
      plantStore.read(plant) match
        case ReadPlantResult.RecordMissing      => LogOperationResult.PlantMissing
        case ReadPlantResult.ReadFailed(reason) =>
          LogOperationResult.LoggingFailed(reason).tap(_ => log.error("log operation", reason))
        case ReadPlantResult.Found(storedPlant) if storedPlant.details.status === PlantStatus.Archived => LogOperationResult.PlantArchived
        case _: ReadPlantResult.Found                                                                  =>
          logAfterValidatingDetails(Operation(OperationId(ids.nextId().toString), plant, date, details))

    private def logAfterValidatingDetails(operation: Operation) =
      referenceValidator.validate(operation.details, maybePrevious = None) match
        case ValidateReferencesResult.Invalid(reason)    => LogOperationResult.InvalidReferences(reason)
        case ValidateReferencesResult.ReadFailed(reason) => reportOperationLoggingFailure(reason)
        case ValidateReferencesResult.Valid              => recordWithMetrics(operation)

    private def recordWithMetrics(operation: Operation) =
      recordOperation(operation) match
        case AddOperationResult.Logged(id) =>
          log.info(s"operation logged ${operation.id.value} for plant ${operation.plantId.value}")
          recordOperationMetrics(operation.plantId, operation.details)
          LogOperationResult.Logged(id)
        case AddOperationResult.LoggingFailed(reason) => reportOperationLoggingFailure(reason)

    private def reportOperationLoggingFailure(reason: Throwable) =
      LogOperationResult.LoggingFailed(reason).tap(_ => log.error("log operation", reason))

    private def recordOperation(operation: Operation) =
      selectSubstrateUpdate(operation, maybeLatest => maybeLatest.forall(previous => isAtLeastAsRecent(operation, previous)))
        .fold(AddOperationResult.LoggingFailed.apply, store.addOperation(operation, _))

    override def editOperation(operation: OperationId, details: OperationDetails): EditOperationResult = lock.exclusively:
      store.getOperation(operation) match
        case GetOperationResult.ReadFailed(reason) => EditOperationResult.EditFailed(reason).tap(_ => log.error("edit operation", reason))
        case GetOperationResult.RecordMissing      => EditOperationResult.OperationMissing
        case GetOperationResult.Read(found) if !hasSameOperationType(found.details, details) =>
          EditOperationResult.OperationTypeMismatch
        case GetOperationResult.Read(found) => editAfterValidatingDetails(found, details)

    private def editAfterValidatingDetails(previous: Operation, details: OperationDetails) =
      referenceValidator.validate(details, previous.details.some) match
        case ValidateReferencesResult.Invalid(reason)    => EditOperationResult.InvalidReferences(reason)
        case ValidateReferencesResult.ReadFailed(reason) => EditOperationResult.EditFailed(reason).tap(_ => log.error("edit operation", reason))
        case ValidateReferencesResult.Valid              =>
          persistOperationEdit(previous.copy(details = details)).tap:
            case EditOperationResult.Edited(edited)     => log.info(s"operation edited ${edited.id.value}")
            case EditOperationResult.EditFailed(reason) => log.error("edit operation", reason)
            case _                                      => ()

    private def persistOperationEdit(operation: Operation) =
      selectSubstrateUpdate(operation, _.exists(_.id.value === operation.id.value))
        .fold(EditOperationResult.EditFailed.apply, store.updateOperation(operation.id, operation.details, _))

    private def selectSubstrateUpdate(operation: Operation, shouldSync: Option[Operation] => Boolean) =
      operation.details match
        case _: OperationDetails.Care      => none[Substrate].asRight
        case repot: OperationDetails.Repot =>
          readLatestRepot(operation.plantId).map(maybeLatest => Option.when(shouldSync(maybeLatest))(repot.substrate))

    private def isAtLeastAsRecent(candidate: Operation, previous: Operation) =
      val dateOrder = candidate.date.compareTo(previous.date)
      dateOrder > 0 || (dateOrder === 0 && candidate.id.value.compareTo(previous.id.value) >= 0)

    override def deleteOperation(operation: OperationId): DeleteOperationResult = lock.exclusively:
      val deletionResult =
        for
          found  <- readOperation(operation)
          _      <- rejectLatestRepot(found)
          result <- deleteOperationRecord(found.id)
        yield result.tap(_ => log.info(s"operation deleted ${found.id.value}"))
      deletionResult.merge

    private def readOperation(operation: OperationId) =
      store.getOperation(operation) match
        case GetOperationResult.Read(found)        => found.asRight
        case GetOperationResult.RecordMissing      => DeleteOperationResult.OperationMissing.asLeft
        case GetOperationResult.ReadFailed(reason) =>
          DeleteOperationResult.DeleteFailed(reason).asLeft[Operation].tap(_ => log.error("delete operation", reason))

    private def rejectLatestRepot(operation: Operation) =
      operation.details match
        case _: OperationDetails.Care  => ().asRight
        case _: OperationDetails.Repot =>
          readLatestRepot(operation.plantId) match
            case Right(Some(latest)) if latest.id.value === operation.id.value =>
              DeleteOperationResult.CannotDeleteLatestRepot.asLeft
            case Right(_)     => ().asRight
            case Left(reason) => DeleteOperationResult.DeleteFailed(reason).asLeft[Unit].tap(_ => log.error("delete operation", reason))

    private def deleteOperationRecord(operation: OperationId) =
      store.removeOperation(operation) match
        case RemoveOperationResult.Removed              => DeleteOperationResult.Deleted.asRight
        case RemoveOperationResult.OperationMissing     => DeleteOperationResult.OperationMissing.asLeft
        case RemoveOperationResult.RemoveFailed(reason) =>
          DeleteOperationResult.DeleteFailed(reason).asLeft[DeleteOperationResult].tap(_ => log.error("delete operation", reason))

    private def recordOperationMetrics(plant: PlantId, details: OperationDetails) =
      details match
        case care: OperationDetails.Care =>
          care.actions.foreach(metrics.incrementAction)
          metrics.incrementMoisture(care.moisture)
          care.pesticides.foreach(metrics.incrementPesticide)
        case repot: OperationDetails.Repot =>
          metrics.incrementRepot(plant)
          repot.substrate.parts.foreach(part => metrics.incrementSubstrateComponent(part.componentId))

    private def readLatestRepot(plant: PlantId) =
      store.getLatestRepot(plant) match
        case GetLatestRepotResult.Found(found)       => found.some.asRight
        case GetLatestRepotResult.NotRecorded        => None.asRight
        case GetLatestRepotResult.ReadFailed(reason) => reason.asLeft

    private def hasSameOperationType(first: OperationDetails, second: OperationDetails) =
      (first, second) match
        case (_: OperationDetails.Care, _: OperationDetails.Care)   => true
        case (_: OperationDetails.Repot, _: OperationDetails.Repot) => true
        case _                                                      => false
