package gardening.adapters.sqlite

import cats.data.NonEmptyList
import cats.syntax.eq.*
import com.augustnagro.magnum.*
import gardening.domain.PlantId
import gardening.domain.plants.*
import gardening.ports.DormancyStore
import gardening.ports.DormancyStore.{ListDormancyPeriodsResult, WriteDormancyResult}

import java.time.LocalDate
import scala.util.Try

object SqliteDormancyStore:
  def make(transactor: Transactor): DormancyStore = LiveSqliteDormancyStore(transactor)

  private case class PeriodRow(id: String, startedDay: Long, maybeEndedDay: Option[Long]) derives DbCodec

  final private class LiveSqliteDormancyStore(transactor: Transactor) extends DormancyStore:
    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def listPeriods(plant: PlantId): ListDormancyPeriodsResult =
      try
        val rows = connect(transactor):
          sql"""select id, started_day, ended_day from dormancy_period
                where plant_id = ${plant.value}
                order by started_day, ended_day is null, ended_day, id""".query[PeriodRow].run()
        val parsed = Try:
          rows.map: row =>
            DormancyPeriod(DormancyPeriodId(row.id), LocalDate.ofEpochDay(row.startedDay), row.maybeEndedDay.map(LocalDate.ofEpochDay))
        parsed.fold(ListDormancyPeriodsResult.ReadFailed.apply, ListDormancyPeriodsResult.Read.apply)
      catch case error: SqlException => ListDormancyPeriodsResult.ReadFailed(error)

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def insertPeriod(plant: PlantId, period: DormancyPeriod): WriteDormancyResult =
      try
        val maybeEndedAt = period.maybeEndedAt.map(_.toEpochDay)
        val _            = transact(transactor):
          sql"""insert into dormancy_period (id, plant_id, started_day, ended_day)
                values (${period.id.value}, ${plant.value}, ${period.startedAt.toEpochDay}, $maybeEndedAt)""".update.run()
        WriteDormancyResult.Written
      catch case error: SqlException => WriteDormancyResult.WriteFailed(error)

    @SuppressWarnings(Array("org.wartremover.warts.Any", "org.wartremover.warts.Throw"))
    override def updatePeriods(plant: PlantId, periods: NonEmptyList[DormancyPeriod]): WriteDormancyResult =
      try
        transact(transactor):
          periods.toList.foreach: period =>
            val maybeEndedAt = period.maybeEndedAt.map(_.toEpochDay)
            val count        = sql"""update dormancy_period set started_day = ${period.startedAt.toEpochDay}, ended_day = $maybeEndedAt
                         where id = ${period.id.value} and plant_id = ${plant.value}""".update.run()
            if count === 0 then throw MissingPeriod(period.id) // scalafix:ok DisableSyntax.throw
        WriteDormancyResult.Written
      catch
        case error @ (_: SqlException | _: MissingPeriod) => WriteDormancyResult.WriteFailed(error)

  final private class MissingPeriod(id: DormancyPeriodId) extends RuntimeException(s"missing dormancy period ${id.value}")
