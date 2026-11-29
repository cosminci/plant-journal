package gardening.ports

import SubstrateStore.{GetSubstrateComponentsResult, AddSubstrateComponentResult, GetSubstrateComponentResult, UpdateSubstrateComponentResult, GetSubstrateMixesResult, SaveSubstrateMixResult, DeleteSubstrateMixResult}
import gardening.domain.*

import java.util.UUID

trait SubstrateStore:
  def getSubstrateComponents: GetSubstrateComponentsResult
  def getSubstrateComponent(id: SubstrateComponentId): GetSubstrateComponentResult
  def addSubstrateComponent(component: SubstrateComponent): AddSubstrateComponentResult
  def updateSubstrateComponent(component: SubstrateComponent): UpdateSubstrateComponentResult
  def getSubstrateMixes: GetSubstrateMixesResult
  def saveSubstrateMix(mix: SubstrateMix): SaveSubstrateMixResult
  def deleteSubstrateMix(id: UUID): DeleteSubstrateMixResult

object SubstrateStore:

  enum GetSubstrateMixesResult:
    case Read(entries: Vector[SubstrateMix])
    case ReadFailed(reason: Throwable)

  enum SaveSubstrateMixResult:
    case Saved(entry: SubstrateMix)
    case SaveFailed(reason: Throwable)

  enum DeleteSubstrateMixResult:
    case Deleted
    case DeleteFailed(reason: Throwable)

  enum GetSubstrateComponentsResult:
    case Read(entries: Vector[SubstrateComponent])
    case ReadFailed(reason: Throwable)

  enum AddSubstrateComponentResult:
    case Added(entry: SubstrateComponent)
    case AddFailed(reason: Throwable)

  enum GetSubstrateComponentResult:
    case Read(component: SubstrateComponent)
    case RecordMissing
    case ReadFailed(reason: Throwable)

  enum UpdateSubstrateComponentResult:
    case Updated
    case UpdateFailed(reason: Throwable)
