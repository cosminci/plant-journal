package gardening.domain.operations

import gardening.domain.*
import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.numeric.*

import java.time.Instant

opaque type OperationId = String
object OperationId:
  def apply(value: String): OperationId         = value
  extension (id: OperationId) def value: String = id

opaque type Note = String
object Note:
  def apply(value: String): Note           = value
  extension (note: Note) def value: String = note

enum ActionType:
  case Watered, Showered, Fertilized, Pesticide, Pruned, NoAction

enum MoistureLevel:
  case Wet, ModeratePlus, ModerateMinus, Dry, NoReading

sealed trait OperationDetails:
  def maybeNote: Option[Note]

object OperationDetails:
  final case class Care(
      actions: Set[ActionType],
      pesticides: Set[PesticideId],
      moisture: MoistureLevel,
      override val maybeNote: Option[Note]
  ) extends OperationDetails
  final case class Repot(
      substrate: Substrate,
      override val maybeNote: Option[Note]
  ) extends OperationDetails

final case class Operation(id: OperationId, plantId: PlantId, date: Instant, details: OperationDetails)

type OperationOffset   = Int :| GreaterEqual[0]
type OperationPageSize = Int :| Interval.Closed[1, 10]
final case class OperationWindow(offset: OperationOffset, size: OperationPageSize)
final case class OperationPage(operations: Vector[Operation], hasNextPage: Boolean)

sealed trait OperationDateRange

object OperationDateRange:
  case object Empty                                                  extends OperationDateRange
  sealed abstract case class Recorded(first: Instant, last: Instant) extends OperationDateRange

  object Recorded:
    def from(dates: List[Instant]): OperationDateRange = dates match
      case Nil           => Empty
      case first :: rest =>
        val (earliest, latest) = rest.foldLeft((first, first)):
          case ((earliest, latest), date) =>
            (if date.isBefore(earliest) then date else earliest, if date.isAfter(latest) then date else latest)
        new Recorded(earliest, latest) {}
