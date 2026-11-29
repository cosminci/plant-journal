package gardening.domain.operations

import gardening.domain.{PesticideId, SubstrateComponentId}

enum GetOperationDateRangeResult:
  case Read(range: OperationDateRange)
  case PlantMissing
  case ReadFailed(reason: Throwable)

enum GetOperationResult:
  case Read(operation: Operation)
  case RecordMissing
  case ReadFailed(reason: Throwable)

enum GetOperationsResult:
  case Read(page: OperationPage)
  case ReadFailed(reason: Throwable)

enum GetLatestRepotResult:
  case Found(operation: Operation)
  case NotRecorded
  case ReadFailed(reason: Throwable)

enum LogOperationResult:
  case Logged(id: OperationId)
  case PlantMissing
  case PlantArchived
  case InvalidReferences(reason: InvalidOperationReferences)
  case LoggingFailed(reason: Throwable)

enum InvalidOperationReferences:
  case UnknownPesticides(ids: Set[PesticideId])
  case UnknownSubstrateComponents(ids: Set[SubstrateComponentId])

enum AddOperationResult:
  case Logged(id: OperationId)
  case LoggingFailed(reason: Throwable)

enum EditOperationResult:
  case Edited(operation: Operation)
  case OperationMissing
  case OperationTypeMismatch
  case InvalidReferences(reason: InvalidOperationReferences)
  case EditFailed(reason: Throwable)

enum DeleteOperationResult:
  case Deleted
  case OperationMissing
  case CannotDeleteLatestRepot
  case DeleteFailed(reason: Throwable)

enum OperationCompensationResult:
  case Compensated
  case CompensationFailed(reason: Throwable)
