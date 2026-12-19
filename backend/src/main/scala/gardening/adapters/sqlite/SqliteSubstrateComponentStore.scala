package gardening.adapters.sqlite

import cats.syntax.traverse.*
import com.augustnagro.magnum.*
import gardening.domain.*
import gardening.usecases.substrates.SubstrateComponentStore
import gardening.usecases.substrates.SubstrateComponentStore.*

import scala.util.Try

object SqliteSubstrateComponentStore:

  def make(transactor: Transactor): SubstrateComponentStore = LiveSqliteSubstrateComponentStore(transactor)

  final private class LiveSqliteSubstrateComponentStore(transactor: Transactor) extends SubstrateComponentStore:

    override def list: GetSubstrateComponentsResult =
      try
        val query      = sql"select id, name, info, status from substrate_component order by rowid"
        val components = decodeOrThrowCorruption(connect(transactor)(query.query[ComponentRow].run()).traverse(toComponent))
        GetSubstrateComponentsResult.Read(components)
      catch case error @ (_: SqlException | _: DatabaseCorruption) => GetSubstrateComponentsResult.ReadFailed(error)

    override def read(id: SubstrateComponentId): GetSubstrateComponentResult =
      try
        connect(transactor)(selectComponent(id.value.toString).query[ComponentRow].run().headOption) match
          case None      => GetSubstrateComponentResult.RecordMissing
          case Some(row) => GetSubstrateComponentResult.Read(decodeOrThrowCorruption(toComponent(row)))
      catch case error @ (_: SqlException | _: DatabaseCorruption) => GetSubstrateComponentResult.ReadFailed(error)

    override def add(component: SubstrateComponent): AddSubstrateComponentResult =
      try
        val maybeInfo = component.data.maybeInfo.map(_.value)
        val row       = ComponentRow(component.id.value.toString, component.data.name.value, maybeInfo, component.status.productPrefix)
        transact(transactor):
          sql"insert into substrate_component (id, name, info, status) values (${row.id}, ${row.name}, ${row.maybeInfo}, ${row.status})".update.run()
        AddSubstrateComponentResult.Added(component)
      catch case error: SqlException => AddSubstrateComponentResult.AddFailed(error)

    override def update(component: SubstrateComponent): UpdateSubstrateComponentResult =
      try
        transact(transactor)(updateComponentRow(component).update.run()) match
          case 1 => UpdateSubstrateComponentResult.Updated
          case _ =>
            UpdateSubstrateComponentResult.UpdateFailed(RuntimeException(s"substrate component not found while updating: ${component.id.value}"))
      catch case error: SqlException => UpdateSubstrateComponentResult.UpdateFailed(error)

    private def selectComponent(id: String) =
      sql"select id, name, info, status from substrate_component where id = $id"

    private def updateComponentRow(component: SubstrateComponent) =
      val data = component.data
      sql"""update substrate_component set name = ${data.name.value}, info = ${data.maybeInfo.map(_.value)},
            status = ${component.status.productPrefix} where id = ${component.id.value.toString}"""

    private def toComponent(row: ComponentRow) =
      val idResult = SubstrateComponentId.parse(row.id).toRight(RuntimeException(s"invalid substrate component id: ${row.id}"))
      for
        id     <- idResult
        status <- Try(SubstrateComponentStatus.valueOf(row.status)).toEither
      yield SubstrateComponent(id, SubstrateComponentData(SubstrateComponentName(row.name), row.maybeInfo.map(SubstrateComponentInfo.apply)), status)

  private case class ComponentRow(id: String, name: String, maybeInfo: Option[String], status: String) derives DbCodec
