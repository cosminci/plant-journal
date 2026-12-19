package gardening.usecases.substrates

import gardening.domain.SubstrateComponentId

import SubstrateComponentReader.FindUnavailableComponentsResult
import language.experimental.captureChecking

trait SubstrateComponentReader:
  def findUnavailable(selected: Set[SubstrateComponentId]): FindUnavailableComponentsResult

object SubstrateComponentReader:
  enum FindUnavailableComponentsResult:
    case Checked(unavailable: Set[SubstrateComponentId])
    case ReadFailed(reason: Throwable)
