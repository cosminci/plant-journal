package gardening.usecases

import gardening.domain.SubstrateComponentId

import SubstrateComponentReader.FindUnavailableComponentsResult
import language.experimental.captureChecking

trait SubstrateComponentReader:
  def findUnavailableComponents(selected: Set[SubstrateComponentId]): FindUnavailableComponentsResult

object SubstrateComponentReader:
  enum FindUnavailableComponentsResult:
    case Checked(unavailable: Set[SubstrateComponentId])
    case ReadFailed(reason: Throwable)
