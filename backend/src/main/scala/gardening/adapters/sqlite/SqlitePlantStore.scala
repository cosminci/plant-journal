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

    override def add(plant: Plant): AddPlantResult =
      try
        transact(transactor):
          sql"insert into plant (id, species, nickname, location, substrate, status, registered_at) values ($plant)".update.run()
        AddPlantResult.Added
      catch case error: SqlException => AddPlantResult.AddFailed(error)

    override def list(status: PlantStatus): ListPlantsResult =
      try
        val rows = connect(transactor):
          val query =
            sql"select id, species, nickname, location, substrate, status, registered_at from plant where status = ${status.productPrefix} order by rowid"
          query.query[Plant].run()
        ListPlantsResult.Listed(rows)
      catch case error: SqlException => ListPlantsResult.ReadFailed(error)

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
        connect(transactor)(selectPlant(plant).query[Plant].run().headOption) match
          case None        => ReadPlantResult.RecordMissing
          case Some(found) => ReadPlantResult.Found(found)
      catch case error: SqlException => ReadPlantResult.ReadFailed(error)

    override def update(plant: Plant): UpdatePlantResult =
      writePlant(plant.id, updatePlantRow(plant))

    override def archive(plant: PlantId): UpdatePlantResult =
      writePlant(plant, sql"update plant set status = ${PlantStatus.Archived} where id = $plant and status = ${PlantStatus.Active}")

    private def writePlant(plant: PlantId, write: Frag) =
      try
        transact(transactor):
          if write.update.run() === 1 then UpdatePlantResult.Updated
          else if sql"select 1 from plant where id = $plant".query[Int].run().nonEmpty then UpdatePlantResult.TransitionRejected
          else UpdatePlantResult.PlantMissing
      catch case error: SqlException => UpdatePlantResult.UpdateFailed(error)

    private def selectPlant(id: PlantId) =
      sql"select id, species, nickname, location, substrate, status, registered_at from plant where id = $id"

    override def listActivePlants(): ListAttentionPlantsResult =
      try
        val rows = connect(transactor):
          sql"select id, registered_at from plant where status = 'Active' order by rowid".query[AttentionPlantRow].run()
        rows.traverse(row => parseTimestamp(row.registeredAt).map(AttentionPlant(PlantId(row.id), _)))
          .fold(ListAttentionPlantsResult.ReadFailed.apply, ListAttentionPlantsResult.Read.apply)
      catch case error: SqlException => ListAttentionPlantsResult.ReadFailed(error)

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

    private def updatePlantRow(plant: Plant) =
      val details = plant.details
      sql"""update plant
            set species = ${details.species},
                nickname = ${details.maybeNickname},
                location = ${details.location},
                substrate = ${details.substrate}
            where id = ${plant.id} and status = ${details.status}"""

  private given DbCodec[Species]     = DbCodec[String].biMap(Species.apply, _.value)
  private given DbCodec[Nickname]    = DbCodec[String].biMap(Nickname.apply, _.value)
  private given DbCodec[Location]    = DbCodec[String].biMap(Location.apply, _.value)
  private given DbCodec[PlantStatus] = DbCodec[String].biMap(PlantStatus.valueOf, _.productPrefix)

  private given DbCodec[Substrate] = DbCodec[String].biMap(
    json => decodeOrThrowCorruption(decode[Substrate](json).leftMap(r => RuntimeException(s"invalid stored substrate: ${r.getMessage}", r))),
    _.asJson.noSpaces
  )

  private given DbCodec[PlantDetails] = DbCodec.derived
  private given DbCodec[Plant]        = DbCodec.derived

  private case class AttentionPlantRow(id: String, registeredAt: String) derives DbCodec
