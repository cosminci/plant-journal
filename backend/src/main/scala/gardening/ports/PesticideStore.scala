package gardening.ports

import PesticideStore.{GetPesticidesResult, AddPesticideResult, GetPesticideResult, UpdatePesticideResult}
import gardening.domain.*

trait PesticideStore:
  def getPesticides: GetPesticidesResult
  def getPesticide(id: PesticideId): GetPesticideResult
  def addPesticide(pesticide: Pesticide): AddPesticideResult
  def updatePesticide(pesticide: Pesticide): UpdatePesticideResult

object PesticideStore:

  enum GetPesticidesResult:
    case Read(entries: Vector[Pesticide])
    case ReadFailed(reason: Throwable)

  enum AddPesticideResult:
    case Added(entry: Pesticide)
    case AddFailed(reason: Throwable)

  enum GetPesticideResult:
    case Read(pesticide: Pesticide)
    case RecordMissing
    case ReadFailed(reason: Throwable)

  enum UpdatePesticideResult:
    case Updated
    case UpdateFailed(reason: Throwable)
