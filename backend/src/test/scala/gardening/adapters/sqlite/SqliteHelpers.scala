package gardening.adapters.sqlite

import java.sql.Connection
import javax.sql.DataSource
import scala.concurrent.duration.*

object SqliteHelpers:

  val lockTimeout: FiniteDuration = 5.seconds

  def makeReadOnly(connection: Connection): Unit =
    val statement = connection.createStatement()
    val _         = statement.execute("PRAGMA query_only = ON")
    statement.close()

  def corruptionMessage(error: Throwable): Option[String] =
    Option(error.getCause).collect { case DatabaseCorruption(reason) => reason.getMessage }

  def execute(dataSource: DataSource, sql: String, parameters: String*): Unit =
    val connection = dataSource.getConnection()
    try
      val statement = connection.prepareStatement(sql)
      try
        parameters.zipWithIndex.foreach((parameter, index) => statement.setString(index + 1, parameter))
        val _ = statement.executeUpdate()
      finally statement.close()
    finally connection.close()
