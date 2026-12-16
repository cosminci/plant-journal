package gardening.app

import com.augustnagro.magnum.Transactor
import gardening.adapters.sqlite.Sqlite
import gardening.adapters.sqlite.SqliteConnection
import gardening.adapters.sqlite.SqliteLocation

import javax.sql.DataSource
import scala.concurrent.duration.FiniteDuration

// Delegates acquisition and release to the SQLite adapter.
// $COVERAGE-OFF$
final class AppResources private (connection: SqliteConnection) extends AutoCloseable:

  val dataSource: DataSource = connection.dataSource
  val transactor: Transactor = connection.transactor

  override def close(): Unit = connection.close()

object AppResources:

  def acquire(database: SqliteLocation, storageLockTimeout: FiniteDuration): AppResources =
    AppResources(Sqlite.make(storageLockTimeout).connect(database))
// $COVERAGE-ON$
