package gardening.adapters.sqlite

import cats.syntax.traverse.*
import com.augustnagro.magnum.*
import gardening.domain.*
import gardening.ports.PesticideStore
import gardening.ports.PesticideStore.AddPesticideResult
import gardening.ports.PesticideStore.ListPesticidesResult
import gardening.ports.PesticideStore.ReadPesticideResult
import gardening.ports.PesticideStore.UpdatePesticideResult

import scala.util.Try

object SqlitePesticideStore:

  def make(transactor: Transactor): PesticideStore = LiveSqlitePesticideStore(transactor)

  final private class LiveSqlitePesticideStore(transactor: Transactor) extends PesticideStore:

    override def list: ListPesticidesResult =
      try
        val query      = sql"select id, name, type, info, status from pesticide order by rowid"
        val pesticides = decodeOrThrowCorruption(connect(transactor)(query.query[PesticideRow].run()).traverse(toPesticide))
        ListPesticidesResult.Listed(pesticides)
      catch case error @ (_: SqlException | _: DatabaseCorruption) => ListPesticidesResult.Failure(error)

    override def read(id: PesticideId): ReadPesticideResult =
      try
        connect(transactor)(selectPesticide(id.value.toString).query[PesticideRow].run().headOption) match
          case None      => ReadPesticideResult.Missing
          case Some(row) => ReadPesticideResult.Found(decodeOrThrowCorruption(toPesticide(row)))
      catch case error @ (_: SqlException | _: DatabaseCorruption) => ReadPesticideResult.Failure(error)

    override def add(pesticide: Pesticide): AddPesticideResult =
      try
        val (id, data)                = (pesticide.id.value.toString, pesticide.data)
        val (name, status, maybeInfo) = (data.name.value, pesticide.status.toString, data.maybeInfo.map(_.value))
        transact(transactor):
          val query = sql"insert into pesticide (id, name, type, info, status) values ($id, $name, ${data.kind.toString}, $maybeInfo, $status)"
          query.update.run()
        AddPesticideResult.Added(pesticide)
      catch case error: SqlException => AddPesticideResult.Failure(error)

    override def update(pesticide: Pesticide): UpdatePesticideResult =
      try
        val data                          = pesticide.data
        val (id, name, status, maybeInfo) = (pesticide.id.value.toString, data.name.value, pesticide.status.toString, data.maybeInfo.map(_.value))
        val command = sql"""update pesticide set name = $name, type = ${data.kind.toString}, info = $maybeInfo, status = $status where id = $id"""
        transact(transactor)(command.update.run()) match
          case 1 => UpdatePesticideResult.Updated
          case _ => UpdatePesticideResult.Failure(RuntimeException(s"pesticide not found while updating: ${pesticide.id.value}"))
      catch case error: SqlException => UpdatePesticideResult.Failure(error)

    private def selectPesticide(id: String) =
      sql"select id, name, type, info, status from pesticide where id = $id"

    private def toPesticide(row: PesticideRow) =
      for
        id     <- PesticideId.parse(row.id).toRight(RuntimeException(s"invalid pesticide id: ${row.id}"))
        kind   <- Try(PesticideType.valueOf(row.kind)).toEither
        status <- Try(PesticideStatus.valueOf(row.status)).toEither
      yield Pesticide(id, PesticideData(PesticideName(row.name), kind, row.maybeInfo.map(PesticideInfo.apply)), status)

  private case class PesticideRow(id: String, name: String, kind: String, maybeInfo: Option[String], status: String) derives DbCodec
