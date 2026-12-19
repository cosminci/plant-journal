package gardening.adapters.sqlite

import cats.syntax.either.*
import cats.syntax.traverse.*
import com.augustnagro.magnum.*
import gardening.domain.*
import gardening.usecases.substrates.SubstrateMixStore
import gardening.usecases.substrates.SubstrateMixStore.*
import io.circe.parser.decode
import io.circe.syntax.*

import java.util.UUID
import scala.util.Try

import Codecs.given

object SqliteSubstrateMixStore:

  def make(transactor: Transactor): SubstrateMixStore = LiveSqliteSubstrateMixStore(transactor)

  final private class LiveSqliteSubstrateMixStore(transactor: Transactor) extends SubstrateMixStore:

    override def list: GetSubstrateMixesResult =
      try
        val query = sql"select id, name, notes, substrate from substrate_mix order by rowid"
        val mixes = decodeOrThrowCorruption(connect(transactor)(query.query[MixRow].run()).traverse(toMix))
        GetSubstrateMixesResult.Read(mixes)
      catch case error @ (_: SqlException | _: DatabaseCorruption) => GetSubstrateMixesResult.ReadFailed(error)

    override def save(mix: SubstrateMix): SaveSubstrateMixResult =
      try
        val row = MixRow(mix.id.toString, mix.name.value, mix.maybeNotes.map(_.value), mix.substrate.asJson.noSpaces)
        transact(transactor):
          sql"insert into substrate_mix (id, name, notes, substrate) values (${row.id}, ${row.name}, ${row.maybeNotes}, ${row.substrate})".update.run()
        SaveSubstrateMixResult.Saved(mix)
      catch case error: SqlException => SaveSubstrateMixResult.SaveFailed(error)

    override def delete(id: UUID): DeleteSubstrateMixResult =
      try
        transact(transactor)(sql"delete from substrate_mix where id = ${id.toString}".update.run())
        DeleteSubstrateMixResult.Deleted
      catch case error: SqlException => DeleteSubstrateMixResult.DeleteFailed(error)

    private def toMix(row: MixRow) =
      for
        id        <- Try(UUID.fromString(row.id)).toEither.leftMap(_ => RuntimeException(s"invalid substrate mix id: ${row.id}"))
        substrate <- decode[Substrate](row.substrate).leftMap(buildInvalidSubstrateError)
      yield SubstrateMix(id, SubstrateMixName(row.name), row.maybeNotes.map(SubstrateMixNotes.apply), substrate)

    private def buildInvalidSubstrateError(reason: io.circe.Error) =
      RuntimeException(s"invalid stored substrate mix substrate: ${reason.getMessage}", reason)

  private case class MixRow(id: String, name: String, maybeNotes: Option[String], substrate: String) derives DbCodec
