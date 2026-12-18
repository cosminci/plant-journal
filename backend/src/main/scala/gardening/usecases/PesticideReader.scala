package gardening.usecases

import gardening.domain.PesticideId

import PesticideReader.FindUnavailablePesticidesResult
import language.experimental.captureChecking

trait PesticideReader:
  def findUnavailable(selected: Set[PesticideId]): FindUnavailablePesticidesResult

object PesticideReader:
  enum FindUnavailablePesticidesResult:
    case Found(unavailable: Set[PesticideId])
    case Failure(reason: Throwable)
