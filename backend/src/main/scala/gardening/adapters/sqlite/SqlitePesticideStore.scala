package gardening.adapters.sqlite

import gardening.ports.PesticideStore.{GetPesticidesResult, AddPesticideResult, GetPesticideResult, UpdatePesticideResult}
import cats.syntax.traverse.*
import com.augustnagro.magnum.*
import gardening.domain.*
import gardening.ports.PesticideStore

import scala.util.Try

object SqlitePesticideStore:

  def make(transactor: Transactor): PesticideStore = LiveSqlitePesticideStore(transactor)

  final private class LiveSqlitePesticideStore(transactor: Transactor) extends PesticideStore:

    override def getPesticides: GetPesticidesResult =
      try
        val query      = sql"select id, name, type, info, status from pesticide order by rowid"
        val pesticides = decodeOrThrowCorruption(connect(transactor)(query.query[PesticideRow].run()).traverse(toPesticide))
        GetPesticidesResult.Read(pesticides)
      catch case error @ (_: SqlException | _: DatabaseCorruption) => GetPesticidesResult.ReadFailed(error)

    override def getPesticide(id: PesticideId): GetPesticideResult =
      try
        connect(transactor)(selectPesticide(id.value.toString).query[PesticideRow].run().headOption) match
          case None      => GetPesticideResult.RecordMissing
          case Some(row) => GetPesticideResult.Read(decodeOrThrowCorruption(toPesticide(row)))
      catch case error @ (_: SqlException | _: DatabaseCorruption) => GetPesticideResult.ReadFailed(error)

    override def addPesticide(pesticide: Pesticide): AddPesticideResult =
      try
        val (id, data)                = (pesticide.id.value.toString, pesticide.data)
        val (name, status, maybeInfo) = (data.name.value, pesticide.status.toString, data.maybeInfo.map(_.value))
        transact(transactor):
          val query = sql"insert into pesticide (id, name, type, info, status) values ($id, $name, ${data.kind.toString}, $maybeInfo, $status)"
          query.update.run()
        AddPesticideResult.Added(pesticide)
      catch case error: SqlException => AddPesticideResult.AddFailed(error)

    override def updatePesticide(pesticide: Pesticide): UpdatePesticideResult =
      try
        val data                          = pesticide.data
        val (id, name, status, maybeInfo) = (pesticide.id.value.toString, data.name.value, pesticide.status.toString, data.maybeInfo.map(_.value))
        val command = sql"""update pesticide set name = $name, type = ${data.kind.toString}, info = $maybeInfo, status = $status where id = $id"""
        transact(transactor)(command.update.run()) match
          case 1 => UpdatePesticideResult.Updated
          case _ => UpdatePesticideResult.UpdateFailed(RuntimeException(s"pesticide not found while updating: ${pesticide.id.value}"))
      catch case error: SqlException => UpdatePesticideResult.UpdateFailed(error)

    private def selectPesticide(id: String) =
      sql"select id, name, type, info, status from pesticide where id = $id"

    private def toPesticide(row: PesticideRow) =
      for
        id     <- PesticideId.parse(row.id).toRight(RuntimeException(s"invalid pesticide id: ${row.id}"))
        kind   <- Try(PesticideType.valueOf(row.kind)).toEither
        status <- Try(PesticideStatus.valueOf(row.status)).toEither
      yield Pesticide(id, PesticideData(PesticideName(row.name), kind, row.maybeInfo.map(PesticideInfo.apply)), status)

  private case class PesticideRow(id: String, name: String, kind: String, maybeInfo: Option[String], status: String) derives DbCodec
