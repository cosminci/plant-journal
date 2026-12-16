package gardening.ports

import gardening.domain.*

import PesticideStore.ListPesticidesResult
import PesticideStore.AddPesticideResult
import PesticideStore.ReadPesticideResult
import PesticideStore.UpdatePesticideResult

trait PesticideStore:
  def list: ListPesticidesResult
  def read(id: PesticideId): ReadPesticideResult
  def add(pesticide: Pesticide): AddPesticideResult
  def update(pesticide: Pesticide): UpdatePesticideResult

object PesticideStore:

  enum ListPesticidesResult:
    case Listed(pesticides: Vector[Pesticide])
    case Failure(reason: Throwable)

  enum AddPesticideResult:
    case Added(pesticide: Pesticide)
    case Failure(reason: Throwable)

  enum ReadPesticideResult:
    case Found(pesticide: Pesticide)
    case Missing
    case Failure(reason: Throwable)

  enum UpdatePesticideResult:
    case Updated
    case Failure(reason: Throwable)
