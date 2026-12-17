package gardening.adapters.sqlite

import cats.syntax.either.*
import cats.syntax.eq.*
import cats.syntax.traverse.*
import com.augustnagro.magnum.*
import gardening.domain.*
import gardening.domain.attention.*
import gardening.domain.plants.*
import gardening.ports.PlantAttentionReader.{ListAttentionPlantsResult, ReadWateringsResult}
import gardening.ports.PlantStore.*
import gardening.ports.{PlantAttentionReader, PlantStore}
import io.circe.parser.decode
import io.circe.syntax.*
import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.numeric.GreaterEqual

import java.time.Instant
import scala.util.Try

import Codecs.given

object SqlitePlantStore:

  def make(transactor: Transactor): PlantStore & PlantAttentionReader = LiveSqlitePlantStore(transactor)

  final private class LiveSqlitePlantStore(transactor: Transactor) extends PlantStore, PlantAttentionReader:

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def add(plant: Plant): AddPlantResult =
      try
        val details = plant.details
        transact(transactor):
          sql"""insert into plant (id, species, nickname, location, substrate, status, registered_at)
                values (${plant.id.value}, ${details.species.value}, ${details.maybeNickname.map(_.value)},
                        ${details.location.value}, ${details.substrate.asJson.noSpaces}, ${details.status.productPrefix},
                        ${sqliteInstant.format(plant.registeredAt)})""".update.run()
        AddPlantResult.Added
      catch case error: SqlException => AddPlantResult.AddFailed(error)

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def list(status: PlantStatus): ListPlantsResult =
      try
        val rows = connect(transactor):
          val query =
            sql"select id, species, nickname, location, substrate, status, registered_at from plant where status = ${status.productPrefix} order by rowid"
          query.query[PlantRow].run()
        ListPlantsResult.Listed(decodeOrThrowCorruption(rows.traverse(toPlant)))
      catch
        case error: SqlException       => ListPlantsResult.ReadFailed(error)
        case error: DatabaseCorruption => ListPlantsResult.ReadFailed(error)

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def countArchived: CountArchivedPlantsResult =
      try
        connect(transactor)(sql"select count(*) from plant where status = 'Archived'".query[Long].run().headOption) match
          case Some(count) =>
            count.refineEither[GreaterEqual[0L]] match
              case Right(checked) => CountArchivedPlantsResult.Counted(checked)
              // SQLite COUNT(*) cannot return a negative number.
              // $COVERAGE-OFF$
              case Left(message) => CountArchivedPlantsResult.ReadFailed(DatabaseCorruption(IllegalStateException(message)))
              // $COVERAGE-ON$
          // COUNT(*) without GROUP BY always returns exactly one row.
          // $COVERAGE-OFF$
          case None => CountArchivedPlantsResult.ReadFailed(DatabaseCorruption(IllegalStateException("archived plant count query returned no row")))
          // $COVERAGE-ON$
      catch case error: SqlException => CountArchivedPlantsResult.ReadFailed(error)

    override def read(plant: PlantId): ReadPlantResult =
      try
        connect(transactor)(selectPlant(plant.value).query[PlantRow].run().headOption) match
          case None      => ReadPlantResult.RecordMissing
          case Some(row) => ReadPlantResult.Found(decodeOrThrowCorruption(toPlant(row)))
      catch
        case error: SqlException       => ReadPlantResult.ReadFailed(error)
        case error: DatabaseCorruption => ReadPlantResult.ReadFailed(error)

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def update(plant: Plant): UpdatePlantResult =
      try
        transact(transactor):
          if updatePlantRow(plant).update.run() === 1 then UpdatePlantResult.Updated
          else if sql"select 1 from plant where id = ${plant.id.value}".query[Int].run().nonEmpty then UpdatePlantResult.TransitionRejected
          else UpdatePlantResult.PlantMissing
      catch case error: SqlException => UpdatePlantResult.UpdateFailed(error)

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    private def selectPlant(id: String) =
      sql"select id, species, nickname, location, substrate, status, registered_at from plant where id = $id"

    private def toPlant(row: PlantRow) =
      for
        registeredAt <- parseTimestamp(row.registeredAt)
        substrate    <- decode[Substrate](row.substrate).leftMap(r => RuntimeException(s"invalid stored substrate: ${r.getMessage}", r))
        // The schema check constrains every stored status to a PlantStatus name.
        // $COVERAGE-OFF$
        status <- PlantStatus.values.find(_.productPrefix === row.status).toRight(RuntimeException(s"invalid state: ${row.status}"))
      // $COVERAGE-ON$
      yield
        val details = PlantDetails(Species(row.species), row.maybeNickname.map(Nickname.apply), Location(row.location), substrate, status)
        Plant(PlantId(row.id), details, registeredAt)

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def listActivePlants(): ListAttentionPlantsResult =
      try
        val rows = connect(transactor):
          sql"select id, registered_at from plant where status = 'Active' order by rowid".query[AttentionPlantRow].run()
        rows.traverse(row => parseTimestamp(row.registeredAt).map(AttentionPlant(PlantId(row.id), _)))
          .fold(ListAttentionPlantsResult.ReadFailed.apply, ListAttentionPlantsResult.Read.apply)
      catch case error: SqlException => ListAttentionPlantsResult.ReadFailed(error)

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    override def readWaterings(plant: PlantId, window: WateringWindow, limit: WateringSampleSize): ReadWateringsResult =
      try
        val maybeFrom  = window.maybeFromInclusive.map(sqliteInstant.format)
        val maybeUntil = window.maybeUntilExclusive.map(sqliteInstant.format)
        val size: Int  = limit
        val dates      = connect(transactor):
          sql"""select date from operation where plant_id = ${plant.value} and is_watering = 1
                and date >= coalesce($maybeFrom, '') and date < coalesce($maybeUntil, '~')
                order by date desc, id desc limit $size""".query[String].run()
        dates.traverse(parseTimestamp).fold(ReadWateringsResult.ReadFailed.apply, ReadWateringsResult.Read.apply)
      catch case error: SqlException => ReadWateringsResult.ReadFailed(error)

    private def parseTimestamp(value: String) =
      Try(Instant.parse(value)).toEither.left.map(error => RuntimeException(s"invalid stored timestamp: $value", error))

    @SuppressWarnings(Array("org.wartremover.warts.Any"))
    private def updatePlantRow(plant: Plant) =
      val details = plant.details
      sql"""update plant
            set species = ${details.species.value},
                nickname = ${details.maybeNickname.map(_.value)},
                location = ${details.location.value},
                substrate = ${details.substrate.asJson.noSpaces},
                status = ${details.status.productPrefix}
            where id = ${plant.id.value} and (status = ${details.status.productPrefix} or (status = 'Active' and ${details.status.productPrefix} = 'Archived'))"""

  private case class PlantRow(
      id: String,
      species: String,
      maybeNickname: Option[String],
      location: String,
      substrate: String,
      status: String,
      registeredAt: String
  ) derives DbCodec

  private case class AttentionPlantRow(id: String, registeredAt: String) derives DbCodec
