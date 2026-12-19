package gardening.usecases.substrates

import gardening.domain.*

import SubstrateComponentStore.*

trait SubstrateComponentStore:
  def list: GetSubstrateComponentsResult
  def read(id: SubstrateComponentId): GetSubstrateComponentResult
  def add(component: SubstrateComponent): AddSubstrateComponentResult
  def update(component: SubstrateComponent): UpdateSubstrateComponentResult

object SubstrateComponentStore:

  enum GetSubstrateComponentsResult:
    case Read(entries: Vector[SubstrateComponent])
    case ReadFailed(reason: Throwable)

  enum GetSubstrateComponentResult:
    case Read(component: SubstrateComponent)
    case RecordMissing
    case ReadFailed(reason: Throwable)

  enum AddSubstrateComponentResult:
    case Added(entry: SubstrateComponent)
    case AddFailed(reason: Throwable)

  enum UpdateSubstrateComponentResult:
    case Updated
    case UpdateFailed(reason: Throwable)
