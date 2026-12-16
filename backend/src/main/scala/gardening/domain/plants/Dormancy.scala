package gardening.domain.plants

import cats.data.NonEmptyList

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

opaque type DormancyPeriodId = String
object DormancyPeriodId:
  def apply(value: String): DormancyPeriodId         = value
  extension (id: DormancyPeriodId) def value: String = id

final case class DormancyPeriod(id: DormancyPeriodId, startedAt: LocalDate, maybeEndedAt: Option[LocalDate])

object DormancyDay:
  def fromInstant(instant: Instant): LocalDate   = LocalDate.ofInstant(instant, ZoneOffset.UTC)
  def toMidnightInstant(day: LocalDate): Instant = day.atStartOfDay().toInstant(ZoneOffset.UTC)

enum DormancyEdit:
  case Start, End
  case CorrectDates(periods: NonEmptyList[DormancyPeriod])
