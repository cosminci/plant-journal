package gardening.usecases

import gardening.ports.OperationStore.{GetOperationDateRangeResult, GetOperationResult, GetOperationsResult, GetLatestRepotResult, AddOperationResult, RemoveOperationResult}
import gardening.ports.OperationStore.{InvalidOperationReferences, EditOperationResult}
import gardening.ports.PesticideStore.GetPesticidesResult
import gardening.ports.PlantStore.GetPlantResult
import gardening.ports.SubstrateStore.GetSubstrateComponentsResult
import OperationLedger.{LogOperationResult, DeleteOperationResult}
import cats.syntax.either.*
import cats.syntax.eq.*
import cats.syntax.option.*
import gardening.domain.*
import gardening.domain.operations.*
import gardening.ports.{OperationStore, PlantStore, SubstrateStore, PesticideStore, OperationLedgerMetricsApi}
import gardening.capabilities.{IdGenerator, ExclusiveLock, Logger}
import gardening.domain.plants.*

import language.experimental.captureChecking

import java.time.Instant
import scala.util.chaining.scalaUtilChainingOps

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
      substrateStore: SubstrateStore^,
      pesticideStore: PesticideStore^,
      idGen: IdGenerator^,
      lock: ExclusiveLock^
  )(using
      log: Logger^,
      metrics: OperationLedgerMetricsApi^
  ): OperationLedger^{store, plantStore, substrateStore, pesticideStore, idGen, lock, log, metrics} =
    new LiveOperationLedger

  final private class LiveOperationLedger(using
      store: OperationStore^,
      plantStore: PlantStore^,
      substrateStore: SubstrateStore^,
      pesticideStore: PesticideStore^,
      idGen: IdGenerator^,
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
      plantStore.getPlant(plant) match
        case GetPlantResult.RecordMissing      => LogOperationResult.PlantMissing
        case GetPlantResult.ReadFailed(reason) =>
          LogOperationResult.LoggingFailed(reason).tap(_ => log.error("log operation", reason))
        case GetPlantResult.Read(found) if found.details.status === PlantStatus.Archived => LogOperationResult.PlantArchived
        case _: GetPlantResult.Read                                                      =>
          validateAndRecord(Operation(OperationId(idGen.nextId().toString), plant, date, details))

    private def validateAndRecord(operation: Operation) =
      validateOperationDetails(operation.details, maybePrevious = None) match
        case Left(ReferenceValidation.Unavailable(reason)) => LogOperationResult.InvalidReferences(reason)
        case Left(ReferenceValidation.ReadFailed(reason))  => failedLog(reason)
        case Right(_)                                      => recordAndObserve(operation)

    private def recordAndObserve(operation: Operation) =
      recordOperation(operation) match
        case AddOperationResult.Logged(id) =>
          log.info(s"operation logged ${operation.id.value} for plant ${operation.plantId.value}")
          recordOperationMetrics(operation.plantId, operation.details)
          LogOperationResult.Logged(id)
        case AddOperationResult.LoggingFailed(reason) => failedLog(reason)

    private def failedLog(reason: Throwable) =
      LogOperationResult.LoggingFailed(reason).tap(_ => log.error("log operation", reason))

    private def recordOperation(operation: Operation) =
      substrateUpdate(operation, maybeLatest => maybeLatest.forall(previous => isAtLeastAsRecent(operation, previous)))
        .fold(AddOperationResult.LoggingFailed.apply, store.addOperation(operation, _))

    override def editOperation(operation: OperationId, details: OperationDetails): EditOperationResult = lock.exclusively:
      store.getOperation(operation) match
        case GetOperationResult.ReadFailed(reason) => EditOperationResult.EditFailed(reason).tap(_ => log.error("edit operation", reason))
        case GetOperationResult.RecordMissing      => EditOperationResult.OperationMissing
        case GetOperationResult.Read(found) if !sameType(found.details, details) =>
          EditOperationResult.OperationTypeMismatch
        case GetOperationResult.Read(found) => validateAndAmend(found, details)

    private def validateAndAmend(previous: Operation, details: OperationDetails) =
      validateOperationDetails(details, previous.details.some) match
        case Left(ReferenceValidation.Unavailable(reason)) => EditOperationResult.InvalidReferences(reason)
        case Left(ReferenceValidation.ReadFailed(reason))  => EditOperationResult.EditFailed(reason).tap(_ => log.error("edit operation", reason))
        case Right(_)                                      =>
          amendOperation(previous.copy(details = details)).tap:
            case EditOperationResult.Edited(edited)     => log.info(s"operation edited ${edited.id.value}")
            case EditOperationResult.EditFailed(reason) => log.error("edit operation", reason)
            case _                                      => ()

    private def amendOperation(operation: Operation) =
      substrateUpdate(operation, _.exists(_.id.value === operation.id.value))
        .fold(EditOperationResult.EditFailed.apply, store.updateOperation(operation.id, operation.details, _))

    private def substrateUpdate(operation: Operation, shouldSync: Option[Operation] => Boolean) =
      operation.details match
        case _: OperationDetails.Care      => none[Substrate].asRight
        case repot: OperationDetails.Repot =>
          latestRepot(operation.plantId).map(maybeLatest => Option.when(shouldSync(maybeLatest))(repot.substrate))

    private def isAtLeastAsRecent(candidate: Operation, previous: Operation) =
      val dateOrder = candidate.date.compareTo(previous.date)
      dateOrder > 0 || (dateOrder === 0 && candidate.id.value.compareTo(previous.id.value) >= 0)

    override def deleteOperation(operation: OperationId): DeleteOperationResult = lock.exclusively:
      val deletionResult =
        for
          found   <- readOperation(operation)
          _       <- rejectLatestRepot(found)
          deleted <- deleteFromStore(found.id)
        yield deleted.tap(_ => log.info(s"operation deleted ${found.id.value}"))
      deletionResult.merge

    private def readOperation(operation: OperationId): Either[DeleteOperationResult, Operation] =
      store.getOperation(operation) match
        case GetOperationResult.Read(found)        => found.asRight
        case GetOperationResult.RecordMissing      => DeleteOperationResult.OperationMissing.asLeft
        case GetOperationResult.ReadFailed(reason) =>
          DeleteOperationResult.DeleteFailed(reason).asLeft.tap(_ => log.error("delete operation", reason))

    private def rejectLatestRepot(operation: Operation): Either[DeleteOperationResult, Unit] =
      operation.details match
        case _: OperationDetails.Care  => ().asRight
        case _: OperationDetails.Repot =>
          latestRepot(operation.plantId).map(_.exists(_.id.value === operation.id.value)) match
            case Right(true)  => DeleteOperationResult.CannotDeleteLatestRepot.asLeft
            case Right(false) => ().asRight
            case Left(reason) => DeleteOperationResult.DeleteFailed(reason).asLeft.tap(_ => log.error("delete operation", reason))

    private def deleteFromStore(operation: OperationId): Either[DeleteOperationResult, DeleteOperationResult] =
      store.removeOperation(operation) match
        case RemoveOperationResult.Removed              => DeleteOperationResult.Deleted.asRight
        case RemoveOperationResult.OperationMissing     => DeleteOperationResult.OperationMissing.asLeft
        case RemoveOperationResult.RemoveFailed(reason) =>
          DeleteOperationResult.DeleteFailed(reason).asLeft.tap(_ => log.error("delete operation", reason))

    private def recordOperationMetrics(plant: PlantId, details: OperationDetails): Unit =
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

    private def validateOperationDetails(details: OperationDetails, maybePrevious: Option[OperationDetails]): Either[ReferenceValidation, Unit] =
      details match
        case op: OperationDetails.Care if
              (op.pesticides.nonEmpty && !op.actions.contains(ActionType.Pesticide)) ||
                (op.actions.contains(ActionType.NoAction) && op.actions.size > 1) =>
          ReferenceValidation.Unavailable(InvalidOperationReferences.InvalidCareActions).asLeft
        case op: OperationDetails.Care =>
          val retained = maybePrevious.collect { case care: OperationDetails.Care => care.pesticides }.getOrElse(Set.empty)
          validatePesticides(op.pesticides.diff(retained))
        case op: OperationDetails.Repot =>
          val retained = maybePrevious.collect { case repot: OperationDetails.Repot => ActiveCatalogReferences.componentIds(repot.substrate) }
            .getOrElse(Set.empty)
          validateSubstrateComponents(ActiveCatalogReferences.componentIds(op.substrate).diff(retained))

    private def validatePesticides(selected: Set[PesticideId]): Either[ReferenceValidation, Unit] =
      if selected.isEmpty then ().asRight
      else
        pesticideStore.getPesticides match
          case GetPesticidesResult.Read(pesticides) =>
            val missing = ActiveCatalogReferences.missingPesticides(selected, pesticides)
            Either.cond(missing.isEmpty, right = (), ReferenceValidation.Unavailable(InvalidOperationReferences.UnknownPesticides(missing)))
          case GetPesticidesResult.ReadFailed(reason) => ReferenceValidation.ReadFailed(reason).asLeft

    private def validateSubstrateComponents(selected: Set[SubstrateComponentId]): Either[ReferenceValidation, Unit] =
      if selected.isEmpty then ().asRight
      else
        substrateStore.getSubstrateComponents match
          case GetSubstrateComponentsResult.Read(components) =>
            val missing = ActiveCatalogReferences.missingComponents(selected, components)
            Either.cond(missing.isEmpty, right = (), ReferenceValidation.Unavailable(InvalidOperationReferences.UnknownSubstrateComponents(missing)))
          case GetSubstrateComponentsResult.ReadFailed(reason) => ReferenceValidation.ReadFailed(reason).asLeft

    private def latestRepot(plant: PlantId) =
      store.getLatestRepot(plant) match
        case GetLatestRepotResult.Found(found)       => found.some.asRight
        case GetLatestRepotResult.NotRecorded        => None.asRight
        case GetLatestRepotResult.ReadFailed(reason) => reason.asLeft

    private def sameType(first: OperationDetails, second: OperationDetails) =
      (first, second) match
        case (_: OperationDetails.Care, _: OperationDetails.Care)   => true
        case (_: OperationDetails.Repot, _: OperationDetails.Repot) => true
        case _                                                      => false
