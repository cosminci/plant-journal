package gardening.usecases.operations

import gardening.domain.*
import gardening.domain.operations.*

import OperationStore.*

trait OperationStore:
  def getLatestRepot(plant: PlantId): GetLatestRepotResult
  def getOperation(operation: OperationId): GetOperationResult
  def addOperation(operation: Operation, maybePlantSubstrate: Option[Substrate]): AddOperationResult
  def updateOperation(operation: OperationId, details: OperationDetails, maybePlantSubstrate: Option[Substrate]): EditOperationResult
  def removeOperation(operation: OperationId): RemoveOperationResult

object OperationStore:

  enum GetOperationResult:
    case Read(operation: Operation)
    case RecordMissing
    case ReadFailed(reason: Throwable)

  enum GetLatestRepotResult:
    case Found(operation: Operation)
    case NotRecorded
    case ReadFailed(reason: Throwable)

  enum AddOperationResult:
    case Logged(id: OperationId)
    case PlantMissing, PlantArchived
    case LoggingFailed(reason: Throwable)

  enum RemoveOperationResult:
    case Removed
    case OperationMissing
    case RemoveFailed(reason: Throwable)

  enum EditOperationResult:
    case Edited(operation: Operation)
    case OperationMissing
    case OperationTypeMismatch
    case InvalidReferences(reason: InvalidOperationReferences)
    case EditFailed(reason: Throwable)

  enum InvalidOperationReferences:
    case InvalidCareActions
    case UnknownPesticides(ids: Set[PesticideId])
    case UnknownSubstrateComponents(ids: Set[SubstrateComponentId])
