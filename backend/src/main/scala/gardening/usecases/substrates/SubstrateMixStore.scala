package gardening.usecases.substrates

import gardening.domain.*

import java.util.UUID

import SubstrateMixStore.*

trait SubstrateMixStore:
  def list: GetSubstrateMixesResult
  def save(mix: SubstrateMix): SaveSubstrateMixResult
  def delete(id: UUID): DeleteSubstrateMixResult

object SubstrateMixStore:

  enum GetSubstrateMixesResult:
    case Read(entries: Vector[SubstrateMix])
    case ReadFailed(reason: Throwable)

  enum SaveSubstrateMixResult:
    case Saved(entry: SubstrateMix)
    case SaveFailed(reason: Throwable)

  enum DeleteSubstrateMixResult:
    case Deleted
    case DeleteFailed(reason: Throwable)
