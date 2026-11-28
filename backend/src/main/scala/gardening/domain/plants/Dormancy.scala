package gardening.domain.plants

import cats.data.NonEmptyList
import java.time.{Instant, LocalDate, ZoneOffset}

opaque type DormancyPeriodId = String
object DormancyPeriodId:
  def apply(value: String): DormancyPeriodId         = value
  extension (id: DormancyPeriodId) def value: String = id

final case class DormancyPeriod(id: DormancyPeriodId, startedAt: LocalDate, maybeEndedAt: Option[LocalDate])

object DormancyDay:
  def fromInstant(instant: Instant): LocalDate = LocalDate.ofInstant(instant, ZoneOffset.UTC)
  def midnight(day: LocalDate): Instant        = day.atStartOfDay().toInstant(ZoneOffset.UTC)

enum DormancyEdit:
  case Start, End
  case CorrectDates(periods: NonEmptyList[DormancyPeriod])

type ListDormancyPeriodsResult   = Either[Throwable, Vector[DormancyPeriod]]
type InsertDormancyPeriodResult  = Either[Throwable, Unit]
type UpdateDormancyPeriodsResult = Either[Throwable, Unit]

enum GetDormancyHistoryResult:
  case Read(periods: Vector[DormancyPeriod])
  case PlantMissing
  case ReadFailed(reason: Throwable)

enum EditDormancyResult:
  case Edited(periods: Vector[DormancyPeriod])
  case PlantMissing, InvalidDates
  case EditFailed(reason: Throwable)
