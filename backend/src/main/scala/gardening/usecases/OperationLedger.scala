package gardening.usecases

import cats.syntax.either.*
import cats.syntax.eq.*
import cats.syntax.option.*
import gardening.capabilities.ExclusiveLock
import gardening.capabilities.IdGenerator
import gardening.capabilities.Logger
import gardening.domain.*
import gardening.domain.operations.*
import gardening.domain.plants.*
import gardening.ports.OperationLedgerMetricsApi
import gardening.ports.OperationStore
import gardening.ports.OperationStore.AddOperationResult
import gardening.ports.OperationStore.EditOperationResult
import gardening.ports.OperationStore.GetLatestRepotResult
import gardening.ports.OperationStore.GetOperationDateRangeResult
import gardening.ports.OperationStore.GetOperationResult
import gardening.ports.OperationStore.GetOperationsResult
import gardening.ports.OperationStore.InvalidOperationReferences
import gardening.ports.OperationStore.RemoveOperationResult
import gardening.ports.PlantStore
import gardening.ports.PlantStore.ReadPlantResult
import gardening.usecases.PesticideCatalog.FindUnavailablePesticidesResult
import gardening.usecases.SubstrateCatalog.FindUnavailableComponentsResult

import java.time.Instant
import scala.util.chaining.scalaUtilChainingOps

import OperationLedger.LogOperationResult
import OperationLedger.DeleteOperationResult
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
      substrateCatalog: SubstrateCatalog^,
      pesticideCatalog: PesticideCatalog^,
      ids: IdGenerator^,
      lock: ExclusiveLock^
  )(using
      log: Logger^,
      metrics: OperationLedgerMetricsApi^
  ): OperationLedger^{store, plantStore, substrateCatalog, pesticideCatalog, ids, lock, log, metrics} =
    new LiveOperationLedger

  final private class LiveOperationLedger(using
      store: OperationStore^,
      plantStore: PlantStore^,
      substrateCatalog: SubstrateCatalog^,
      pesticideCatalog: PesticideCatalog^,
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
      validateOperationDetails(operation.details, maybePrevious = None) match
        case Left(ReferenceValidation.Unavailable(reason)) => LogOperationResult.InvalidReferences(reason)
        case Left(ReferenceValidation.ReadFailed(reason))  => reportOperationLoggingFailure(reason)
        case Right(_)                                      => recordWithMetrics(operation)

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
      validateOperationDetails(details, previous.details.some) match
        case Left(ReferenceValidation.Unavailable(reason)) => EditOperationResult.InvalidReferences(reason)
        case Left(ReferenceValidation.ReadFailed(reason))  => EditOperationResult.EditFailed(reason).tap(_ => log.error("edit operation", reason))
        case Right(_)                                      =>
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
          readLatestRepot(operation.plantId).map(_.exists(_.id.value === operation.id.value)) match
            case Right(true)  => DeleteOperationResult.CannotDeleteLatestRepot.asLeft
            case Right(false) => ().asRight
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

    private enum ReferenceValidation:
      case Unavailable(reason: InvalidOperationReferences)
      case ReadFailed(reason: Throwable)

    private def validateOperationDetails(details: OperationDetails, maybePrevious: Option[OperationDetails]) =
      details match
        case op: OperationDetails.Care if
              (op.pesticides.nonEmpty && !op.actions.contains(ActionType.Pesticide)) ||
                (op.actions.contains(ActionType.NoAction) && op.actions.size > 1) =>
          ReferenceValidation.Unavailable(InvalidOperationReferences.InvalidCareActions).asLeft
        case op: OperationDetails.Care =>
          val retained = maybePrevious.collect { case care: OperationDetails.Care => care.pesticides }.getOrElse(Set.empty)
          validatePesticides(op.pesticides.diff(retained))
        case op: OperationDetails.Repot =>
          val retained = maybePrevious.collect { case repot: OperationDetails.Repot => componentIds(repot.substrate) }.getOrElse(Set.empty)
          validateSubstrateComponents(componentIds(op.substrate).diff(retained))

    private def componentIds(substrate: Substrate) =
      substrate.parts.iterator.map(_.componentId).toSet

    private def validatePesticides(selected: Set[PesticideId]) =
      if selected.isEmpty then ().asRight
      else
        pesticideCatalog.findUnavailable(selected) match
          case FindUnavailablePesticidesResult.Found(unavailable) =>
            Either.cond(unavailable.isEmpty, right = (), ReferenceValidation.Unavailable(InvalidOperationReferences.UnknownPesticides(unavailable)))
          case FindUnavailablePesticidesResult.Failure(reason) => ReferenceValidation.ReadFailed(reason).asLeft

    private def validateSubstrateComponents(selected: Set[SubstrateComponentId]) =
      if selected.isEmpty then ().asRight
      else
        substrateCatalog.findUnavailableComponents(selected) match
          case FindUnavailableComponentsResult.Checked(unavailable) =>
            if unavailable.isEmpty then ().asRight
            else ReferenceValidation.Unavailable(InvalidOperationReferences.UnknownSubstrateComponents(unavailable)).asLeft
          case FindUnavailableComponentsResult.ReadFailed(reason) => ReferenceValidation.ReadFailed(reason).asLeft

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
