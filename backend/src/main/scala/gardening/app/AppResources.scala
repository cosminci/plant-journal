package gardening.app

import gardening.adapters.sqlite.{Sqlite, SqliteConnection, SqliteLocation}

import scala.concurrent.duration.FiniteDuration

// Delegates acquisition and release to the SQLite adapter.
// $COVERAGE-OFF$
final class AppResources private (connection: SqliteConnection) extends AutoCloseable:

  val dataSource = connection.dataSource
  val transactor = connection.transactor

  override def close(): Unit = connection.close()

object AppResources:

  def acquire(database: SqliteLocation, storageLockTimeout: FiniteDuration): AppResources =
    AppResources(Sqlite.make(storageLockTimeout).connect(database))
// $COVERAGE-ON$
